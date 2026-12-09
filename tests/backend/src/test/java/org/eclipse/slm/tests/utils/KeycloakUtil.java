package org.eclipse.slm.tests.utils;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.eclipse.slm.tests.stack.TestConfig;

import java.util.Base64;

import static io.restassured.RestAssured.given;

public class KeycloakUtil {

    public static String getKeycloakAccessToken()
    {
        return getKeycloakAccessToken(TestConfig.KEYCLOAK_USERNAME, TestConfig.KEYCLOAK_PASSWORD);
    }

    /** Access token of any user of the realm (password grant of the ui client). */
    public static String getKeycloakAccessToken(String username, String password)
    {
        try {
            String accessToken = given().spec(TestConfig.KEYCLOAK_SERVICE_SPEC)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .formParam("grant_type", "password")
                    .formParam("client_id", "ui")
                    .formParam("username", username)
                    .formParam("password", password)
                    .post("/protocol/openid-connect/token")
                    .then()
                    .assertThat().statusCode(200)
                    .extract().response().jsonPath().getString("access_token");

            return accessToken;
        } catch (Exception ex) {
            throw new KeycloakAuthException("Failed to obtain access token from Keycloak", ex);
        }
    }

    public static String getKeycloakUserUuid() throws KeycloakAuthException {
        return getUserUuid(getKeycloakAccessToken());
    }

    /** Claims of an access token (payload, not verified). */
    public static JsonNode getClaims(String accessToken) throws KeycloakAuthException {
        try {
            String[] chunks = accessToken.split("\\.");
            return JsonMapper.builder().build().readTree(new String(Base64.getUrlDecoder().decode(chunks[1])));
        } catch (JacksonException e) {
            throw new KeycloakAuthException("Failed to parse access token", e);
        }
    }

    public static String getUserUuid(String accessToken) throws KeycloakAuthException {
        try {
            String[] chunks = accessToken.split("\\.");
            Base64.Decoder decoder = Base64.getUrlDecoder();
            String payload = new String(decoder.decode(chunks[1]));
            JsonNode jsonNode = JsonMapper.builder().build().readTree(payload);

            return jsonNode.get("sub").asString();
        } catch (JacksonException e) {
            throw new KeycloakAuthException("Failed to parse access token", e);
        }
    }

    public static String getKeycloakFullPathUserGroupId() throws KeycloakAuthException {
        var userId = getKeycloakUserUuid();
        return "/users/" + userId;
    }

}
