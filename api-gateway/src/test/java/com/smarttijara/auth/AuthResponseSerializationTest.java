package com.smarttijara.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AuthResponseSerializationTest {

    private static final String JWT = "eyJhbGciOiJIUzI1NiJ9.payload.signature";
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();

    @Test
    void loginAndSessionPayloadOmitsRawJwt() throws Exception {
        AuthDTOs.AuthResponse response = new AuthDTOs.AuthResponse(
                JWT,
                UUID.randomUUID(),
                "Seller",
                AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING,
                "/dashboard");

        assertThat(response.token()).isEqualTo(JWT);
        assertThat(response.toString()).doesNotContain(JWT);
        JsonNode json = mapper.valueToTree(response);
        assertJwtIsNotAResponseField(json);
        assertThat(json.path("redirectTo").asText()).isEqualTo("/dashboard");
        JsonNode again = mapper.valueToTree(response);
        assertThat(again.path("sessionMarker").asText()).isEqualTo(json.path("sessionMarker").asText());
        JsonNode other = mapper.valueToTree(new AuthDTOs.AuthResponse(
                JWT + "x",
                UUID.randomUUID(),
                "Seller",
                AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING,
                "/dashboard"));
        assertThat(other.path("sessionMarker").asText()).isNotEqualTo(json.path("sessionMarker").asText());
        assertThat(other.toString()).doesNotContain(JWT);
    }

    @Test
    void registerPayloadOmitsRawJwt() throws Exception {
        AuthDTOs.RegisterResponse response = new AuthDTOs.RegisterResponse(
                JWT,
                UUID.randomUUID(),
                "Seller",
                null,
                AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING,
                "Registration completed successfully. The QR code will be generated later.");

        assertThat(response.token()).isEqualTo(JWT);
        assertThat(response.toString()).doesNotContain(JWT);
        JsonNode json = mapper.valueToTree(response);
        assertJwtIsNotAResponseField(json);
        assertThat(json.path("registrationMessage").asText()).contains("Registration completed");
    }

    private static void assertJwtIsNotAResponseField(JsonNode json) {
        assertThat(json.has("token")).isFalse();
        assertThat(json.toString()).doesNotContain(JWT);
        String marker = json.path("sessionMarker").asText();
        assertThat(marker).matches("s1_[0-9a-f]{32}");
        assertThat(marker).doesNotContain(".").isNotEqualTo(JWT);
    }
}
