
package com.tailorly.tailorly_backend.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tailorly.tailorly_backend.config.GeminiProperties;
import com.tailorly.tailorly_backend.dto.request.GenerateResumeRequest;
import com.tailorly.tailorly_backend.dto.resume.CertificationData;
import com.tailorly.tailorly_backend.dto.resume.ContactData;
import com.tailorly.tailorly_backend.dto.resume.EducationData;
import com.tailorly.tailorly_backend.dto.resume.ProjectData;
import com.tailorly.tailorly_backend.dto.resume.ResumeData;
import com.tailorly.tailorly_backend.dto.response.GenerateResumeResponse;
import com.tailorly.tailorly_backend.exception.OpenAiException;
import com.tailorly.tailorly_backend.service.OpenAiService;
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
public class OpenAiServiceImpl implements OpenAiService {

    private static final String GEMINI_API_URL =
            "https://generativelanguage.googleapis.com/v1beta/models/";

    private final RestClient geminiRestClient;
    private final GeminiProperties geminiProperties;
    private final ObjectMapper objectMapper;

    @Override
    public GenerateResumeResponse generateResume(
            GenerateResumeRequest request) {

        String prompt = OpenAiPromptBuilder.buildResumePrompt(
                request.getResumeText(),
                request.getJobDescription(),
                request.getCustomPrompt()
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
                            "maxOutputTokens", 8192
                    )
            );

            JsonNode response = geminiRestClient.post()
                    .uri(GEMINI_API_URL
                            + geminiProperties.getModel()
                            + ":generateContent")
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
                        "Gemini returned an empty response"
                );
            }

            JsonNode candidates = response.path("candidates");

            if (!candidates.isArray() || candidates.isEmpty()) {
                throw new OpenAiException(
                        "Gemini returned no resume candidates"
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
                        "Gemini returned empty resume content"
                );
            }

            // Remove accidental Markdown code fences.
            json = json.trim();

            if (json.startsWith("```json")) {
                json = json.substring(7).trim();
            } else if (json.startsWith("```")) {
                json = json.substring(3).trim();
            }

            if (json.endsWith("```")) {
                json = json.substring(0, json.length() - 3).trim();
            }

            // Convert Gemini JSON response into ResumeData.
            ResumeData resume = objectMapper.readValue(
                    json,
                    ResumeData.class
            );

            resume = normalizeResume(resume);

            if (resume.getFullName() == null
                    || resume.getFullName().isBlank()) {

                throw new OpenAiException(
                        "Gemini returned an invalid resume"
                );
            }

            return GenerateResumeResponse.builder()
                    .resume(resume)
                    .format("JSON")
                    .build();

        } catch (OpenAiException e) {

            throw e;

        } catch (RestClientResponseException e) {

            throw new OpenAiException(
                    "Gemini API error: HTTP "
                            + e.getStatusCode().value()
                            + ". Check your Gemini API key, model and quota."
            );

        } catch (Exception e) {

            throw new OpenAiException(
                    "Failed to generate resume: " + e.getMessage()
            );
        }
    }

    private ResumeData normalizeResume(ResumeData resume) {

        if (resume == null) {
            throw new OpenAiException(
                    "Gemini returned an empty resume"
            );
        }

        if (resume.getContact() == null) {
            resume.setContact(new ContactData());
        }

        if (resume.getSkills() == null) {
            resume.setSkills(new ArrayList<>());
        }

        if (resume.getProjects() == null) {
            resume.setProjects(new ArrayList<>());
        } else {

            List<ProjectData> projects = new ArrayList<>();

            for (ProjectData project : resume.getProjects()) {
                if (project != null) {
                    projects.add(project);
                }
            }

            resume.setProjects(projects);
        }

        if (resume.getEducation() == null) {
            resume.setEducation(new ArrayList<>());
        } else {

            List<EducationData> educationList = new ArrayList<>();

            for (EducationData education : resume.getEducation()) {
                if (education != null) {
                    educationList.add(education);
                }
            }

            resume.setEducation(educationList);
        }

        if (resume.getCertifications() == null) {
            resume.setCertifications(new ArrayList<>());
        } else {

            List<CertificationData> certifications = new ArrayList<>();

            for (CertificationData certification :
                    resume.getCertifications()) {

                if (certification != null) {
                    certifications.add(certification);
                }
            }

            resume.setCertifications(certifications);
        }

        trim(resume.getContact());
        trimResumeFields(resume);

        return resume;
    }

    private void trimResumeFields(ResumeData resume) {

        resume.setFullName(trimToEmpty(resume.getFullName()));
        resume.setHeadline(trimToEmpty(resume.getHeadline()));
        resume.setSummary(trimToEmpty(resume.getSummary()));

        if (resume.getSkills() != null) {

            resume.getSkills().replaceAll(this::trimToEmpty);
            resume.getSkills().removeIf(String::isBlank);
        }

        if (resume.getProjects() != null) {

            for (ProjectData project : resume.getProjects()) {

                project.setTitle(
                        trimToEmpty(project.getTitle())
                );

                project.setDescription(
                        trimToEmpty(project.getDescription())
                );
            }
        }

        if (resume.getEducation() != null) {

            for (EducationData education : resume.getEducation()) {

                education.setInstitution(
                        trimToEmpty(education.getInstitution())
                );

                education.setDegree(
                        trimToEmpty(education.getDegree())
                );

                education.setFieldOfStudy(
                        trimToEmpty(education.getFieldOfStudy())
                );

                education.setStartDate(
                        trimToEmpty(education.getStartDate())
                );

                education.setEndDate(
                        trimToEmpty(education.getEndDate())
                );

                education.setDetails(
                        trimToEmpty(education.getDetails())
                );
            }
        }

        if (resume.getCertifications() != null) {

            for (CertificationData certification :
                    resume.getCertifications()) {

                certification.setName(
                        trimToEmpty(certification.getName())
                );

                certification.setIssuer(
                        trimToEmpty(certification.getIssuer())
                );

                certification.setDate(
                        trimToEmpty(certification.getDate())
                );
            }
        }
    }

    private void trim(ContactData contact) {

        if (contact == null) {
            return;
        }

        contact.setEmail(trimToEmpty(contact.getEmail()));
        contact.setPhone(trimToEmpty(contact.getPhone()));
        contact.setLocation(trimToEmpty(contact.getLocation()));
        contact.setLinkedin(trimToEmpty(contact.getLinkedin()));
        contact.setGithub(trimToEmpty(contact.getGithub()));
        contact.setWebsite(trimToEmpty(contact.getWebsite()));
    }

    private String trimToEmpty(String value) {

        if (value == null) {
            return "";
        }

        return value.trim();
    }
}
