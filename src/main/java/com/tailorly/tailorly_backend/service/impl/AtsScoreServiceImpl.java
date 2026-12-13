
package com.tailorly.tailorly_backend.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tailorly.tailorly_backend.config.GeminiProperties;
import com.tailorly.tailorly_backend.dto.request.AtsScoreRequest;
import com.tailorly.tailorly_backend.dto.response.ApiResponse;
import com.tailorly.tailorly_backend.dto.response.AtsScoreResponse;
import com.tailorly.tailorly_backend.exception.OpenAiException;
import com.tailorly.tailorly_backend.model.AtsScoreResult;
import com.tailorly.tailorly_backend.service.AtsScoreService;
import com.tailorly.tailorly_backend.service.ResumeParserService;
import com.tailorly.tailorly_backend.service.SubscriptionService;
import com.tailorly.tailorly_backend.util.MultipartFileTempFileExecutor;
import com.tailorly.tailorly_backend.util.OpenAiPromptBuilder;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class AtsScoreServiceImpl implements AtsScoreService {

    private static final String GEMINI_API_URL =
            "https://generativelanguage.googleapis.com/v1beta/models/";

    private final ResumeParserService resumeParserService;
    private final SubscriptionService subscriptionService;
    private final RestClient geminiRestClient;
    private final GeminiProperties geminiProperties;
    private final ObjectMapper objectMapper;

    @Override
    public ApiResponse<AtsScoreResponse> scoreResume(
            AtsScoreRequest request) {

        if (request == null) {
            throw new IllegalArgumentException(
                    "ATS score request is required"
            );
        }

        subscriptionService.enforceAtsAccess();

        return MultipartFileTempFileExecutor.withTemporaryFile(
                request.getResumeFile(),
                "tailorly-ats-resume-",
                tempFile -> {

                    String resumeText =
                            resumeParserService.extractText(tempFile);

                    AtsScoreResult result = buildAtsScoreResult(
                            resumeText,
                            request.getJobDescription()
                    );

                    return ApiResponse.<AtsScoreResponse>builder()
                            .success(true)
                            .message("ATS score generated successfully")
                            .data(
                                    AtsScoreResponse.builder()
                                            .atsScoreResult(result)
                                            .format("JSON")
                                            .build()
                            )
                            .build();
                }
        );
    }

    private AtsScoreResult buildAtsScoreResult(
            String resumeText,
            String jobDescription) {

        String prompt = OpenAiPromptBuilder.buildAtsScorePrompt(
                resumeText,
                jobDescription
        );

        try {

            Map<String, Object> requestBody = Map.of(
                    "contents", List.of(
                            Map.of(
                                    "role", "user",
                                    "parts", List.of(
                                            Map.of("text", prompt)
                                    )
                            )
                    ),
                    "generationConfig", Map.of(
                            "responseMimeType", "application/json",
                            "temperature", 0.2,
                            "maxOutputTokens", 4096
                    )
            );

            JsonNode response = geminiRestClient.post()
                    .uri(
                            GEMINI_API_URL
                                    + geminiProperties.getModel()
                                    + ":generateContent"
                    )
                    .header(
                            "x-goog-api-key",
                            geminiProperties.getApiKey()
                    )
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(requestBody)
                    .retrieve()
                    .body(JsonNode.class);

            if (response == null) {
                throw new OpenAiException(
                        "Gemini returned an empty ATS response"
                );
            }

            JsonNode candidates = response.path("candidates");

            if (!candidates.isArray() || candidates.isEmpty()) {
                throw new OpenAiException(
                        "Gemini returned no ATS score candidates"
                );
            }

            JsonNode parts = candidates.get(0)
                    .path("content")
                    .path("parts");

            String json = null;

            if (parts.isArray()) {
                for (JsonNode part : parts) {
                    if (part.hasNonNull("text")) {
                        json = part.get("text").asText();
                        break;
                    }
                }
            }

            if (json == null || json.isBlank()) {
                throw new OpenAiException(
                        "Gemini returned empty ATS score content"
                );
            }

            json = json.trim();

            if (json.startsWith("```json")) {
                json = json.substring(7).trim();
            } else if (json.startsWith("```")) {
                json = json.substring(3).trim();
            }

            if (json.endsWith("```")) {
                json = json.substring(0, json.length() - 3).trim();
            }

            AtsScoreResult result = objectMapper.readValue(
                    json,
                    AtsScoreResult.class
            );

            return normalizeAtsScoreResult(result);

        } catch (OpenAiException e) {

            throw e;

        } catch (RestClientResponseException e) {

            throw new OpenAiException(
                    "Gemini ATS API error: HTTP "
                            + e.getStatusCode().value()
                            + ". Check your API key, model and quota."
            );

        } catch (Exception e) {

            throw new OpenAiException(
                    "Failed to generate ATS score: " + e.getMessage()
            );
        }
    }

    private AtsScoreResult normalizeAtsScoreResult(
            AtsScoreResult result) {

        if (result == null) {
            throw new OpenAiException(
                    "Gemini returned an empty ATS score"
            );
        }

        validateScore("overallScore", result.getOverallScore());
        validateScore("keywordScore", result.getKeywordScore());
        validateScore("formatScore", result.getFormatScore());
        validateScore("summaryScore", result.getSummaryScore());
        validateScore("skillsScore", result.getSkillsScore());
        validateScore("experienceScore", result.getExperienceScore());
        validateScore("educationScore", result.getEducationScore());
        validateScore("grammarScore", result.getGrammarScore());
        validateScore("atsScore", result.getAtsScore());

        result.setMissingKeywords(
                normalizeList(result.getMissingKeywords())
        );

        result.setRecommendations(
                normalizeList(result.getRecommendations())
        );

        return result;
    }

    private void validateScore(String fieldName, Integer score) {

        if (score == null) {
            throw new OpenAiException(
                    "Gemini returned an invalid ATS score: missing "
                            + fieldName
            );
        }

        if (score < 0 || score > 100) {
            throw new OpenAiException(
                    "Gemini returned an invalid ATS score: "
                            + fieldName
                            + " must be between 0 and 100"
            );
        }
    }

    private List<String> normalizeList(List<String> values) {

        if (values == null) {
            return new ArrayList<>();
        }

        List<String> normalized = new ArrayList<>();

        for (String value : values) {

            if (value != null) {

                String trimmed = value.trim();

                if (!trimmed.isBlank()) {
                    normalized.add(trimmed);
                }
            }
        }

        return normalized;
    }
}
