package com.linkchat.integration;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class ChatApiIntegrationTest {

    @Container
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16-alpine")
            .withDatabaseName("linkchat_test")
            .withUsername("linkchat")
            .withPassword("linkchat");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("app.upload-dir", () -> "target/test-uploads");
    }

    @Autowired MockMvc mockMvc;
    @Autowired JsonMapper jsonMapper;

    @Test
    void sameVisitorResumesSameConversationFromSameInvite() throws Exception {
        String token = "integration-browser-token";

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/visitors/profile")
                        .file(new org.springframework.mock.web.MockMultipartFile(
                                "browserToken", "", "text/plain", token.getBytes()))
                        .file(new org.springframework.mock.web.MockMultipartFile(
                                "displayName", "", "text/plain", "Integration Visitor".getBytes()))
                        .param("replaceImages", "false"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("Integration Visitor"));

        String requestBody = jsonMapper.writeValueAsString(new BrowserTokenRequest(token));

        mockMvc.perform(post("/api/invites/demo/conversations/resume")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.found").value(false));

        String firstBody = mockMvc.perform(post("/api/invites/demo/conversations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        String secondBody = mockMvc.perform(post("/api/invites/demo/conversations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        JsonNode first = jsonMapper.readTree(firstBody);
        JsonNode second = jsonMapper.readTree(secondBody);

        assertThat(first.get("conversationId").asText())
                .isEqualTo(second.get("conversationId").asText());
        assertThat(second.at("/visitor/displayName").asText()).isEqualTo("Integration Visitor");
        mockMvc.perform(post("/api/invites/demo/conversations/resume")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.found").value(true))
                .andExpect(jsonPath("$.conversation.conversationId").value(first.get("conversationId").asText()));
        mockMvc.perform(post("/api/invites/demo/conversations/resume")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(new BrowserTokenRequest("different-browser-token"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.found").value(false));
    }

    @Test
    void unknownInviteReturnsStructured404() throws Exception {
        mockMvc.perform(post("/api/invites/not-real/conversations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(new BrowserTokenRequest("some-token"))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"))
                .andExpect(jsonPath("$.requestId").isNotEmpty())
                .andExpect(jsonPath("$.path").value("/api/invites/not-real/conversations"));
    }

    @Test
    void blankBrowserTokenReturnsValidationError() throws Exception {
        mockMvc.perform(post("/api/visitors/lookup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"browserToken\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.validationErrors.browserToken").value("browserToken is required"));
    }

    @Test
    void browserMultipartPaymentSettingsSaveAndReload() throws Exception {
        var auth = org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt()
                .jwt(j -> j.subject("payment-settings-test"));
        mockMvc.perform(post("/api/invites")
                        .with(auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"Payment settings test owner\"}"))
                .andExpect(status().isCreated());
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/me/profile")
                        .with(auth)
                        .param("chatPrice", "25")
                        .param("paymentEnabled", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.chatPrice").value(25))
                .andExpect(jsonPath("$.paymentEnabled").value(true));
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/me/profile").with(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paymentEnabled").value(true));
    }

    private record BrowserTokenRequest(String browserToken) {
    }
}
