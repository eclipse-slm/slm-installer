package org.eclipse.slm.tests.stack;

import org.eclipse.slm.tests.utils.KeycloakUtil;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import org.junit.jupiter.api.Assertions;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;

/**
 * Registers and removes test resources in the resource management. The Dc*Test classes only use resources they
 * created themselves, so they can run against an instance that already holds other resources.
 */
final class TestResourceSupport {

    static final Duration POLL_INTERVAL = Duration.ofSeconds(5);

    private TestResourceSupport() {
    }

    static RequestSpecification resourceManagement() {
        return given()
                .baseUri(TestConfig.RESOURCE_MANAGEMENT_BASE_URL)
                .port(TestConfig.RESOURCE_MANAGEMENT_PORT)
                .basePath(TestConfig.RESOURCE_MANAGEMENT_BASE_PATH)
                .relaxedHTTPSValidation()
                .auth().preemptive().oauth2(KeycloakUtil.getKeycloakAccessToken());
    }

    static void waitUntil(String what, Duration timeout, BooleanSupplier condition) throws InterruptedException {
        var deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(POLL_INTERVAL.toMillis());
        }
        Assertions.fail(what + " timed out after " + timeout);
    }

    /**
     * Registers the resource with an SSH credential and remote access; fails if a resource with its IP exists already.
     *
     * @return id of the new resource
     */
    static String createResource(TestResource testResource) {
        var existing = resourceManagement()
                .get("/resources")
                .then()
                .assertThat().statusCode(200).extract().body().path("find{ it.ip == '" + testResource.ip + "' }.id");
        Assertions.assertNull(existing, "A resource with IP " + testResource.ip + " already exists: "
                + "the test only uses resources it creates itself, choose other TEST_RESOURCES");

        var resourceCreateRequest = new HashMap<String, Object>();
        resourceCreateRequest.put("resourceHostname", testResource.hostname);
        resourceCreateRequest.put("resourceIp", testResource.ip);
        resourceCreateRequest.put("fullPathOwnerGroupId", KeycloakUtil.getKeycloakFullPathUserGroupId());
        var digitalNameplate = new HashMap<String, String>();
        digitalNameplate.put("uriOfTheProduct", "N/A");
        digitalNameplate.put("manufacturerName", "N/A");
        digitalNameplate.put("manufacturerProductDesignation", "N/A");
        digitalNameplate.put("addressInformation", "N/A");
        digitalNameplate.put("serialNumber", "N/A");
        resourceCreateRequest.put("digitalNameplateV3", digitalNameplate);
        var resourceId = resourceManagement()
                .log().all()
                .contentType(ContentType.JSON)
                .body(resourceCreateRequest)
                .post("/resources")
                .then()
                .assertThat().statusCode(201).extract().body().asString().replace("\"", "");
        try {
            UUID.fromString(resourceId);
        } catch (IllegalArgumentException exception) {
            Assertions.fail("Response string '" + resourceId + "' from addResource request is not an UUID");
        }

        var credentialId = UUID.randomUUID();
        var credential = new HashMap<String, Object>();
        credential.put("id", credentialId.toString());
        credential.put("name", "test-credential-" + credentialId);
        credential.put("scopesRaw", List.of("REMOTE_ACCESS"));
        credential.put("data", testResource.credentialData());

        var credentialCreateRequest = new HashMap<String, Object>();
        credentialCreateRequest.put("credential", credential);
        credentialCreateRequest.put("entityLinks", List.of());
        credentialCreateRequest.put("fullPathOwnerGroupId", KeycloakUtil.getKeycloakFullPathUserGroupId());

        // no request logging: the request holds the password or the private key of the resource
        given().auth().preemptive().oauth2(KeycloakUtil.getKeycloakAccessToken())
                .baseUri(TestConfig.PLATFORM_MANAGEMENT_BASE_URL)
                .port(TestConfig.PLATFORM_MANAGEMENT_PORT)
                .basePath(TestConfig.PLATFORM_MANAGEMENT_BASE_PATH)
                .relaxedHTTPSValidation()
                .contentType(ContentType.JSON)
                .body(credentialCreateRequest)
                .put("/credentials/" + credentialId)
                .then()
                .assertThat().statusCode(200);

        var remoteAccessRequest = new HashMap<String, Object>();
        remoteAccessRequest.put("fullPathOwnerGroupId", KeycloakUtil.getKeycloakFullPathUserGroupId());
        remoteAccessRequest.put("credentialId", credentialId.toString());
        remoteAccessRequest.put("username", testResource.username);
        remoteAccessRequest.put("connectionPort", 22);
        remoteAccessRequest.put("connectionType", "ssh");

        resourceManagement()
                .log().all()
                .contentType(ContentType.JSON)
                .body(remoteAccessRequest)
                .post("/resources/" + resourceId + "/remote-access")
                .then()
                .assertThat().statusCode(200);

        resourceManagement()
                .get("/resources")
                .then()
                .assertThat().statusCode(200).body("id", hasItem(resourceId));
        return resourceId;
    }

    static void deleteResource(String resourceId) {
        resourceManagement()
                .log().all()
                .delete("/resources/" + resourceId)
                .then()
                .assertThat().statusCode(200);

        resourceManagement()
                .get("/resources")
                .then()
                .assertThat().statusCode(200).body("id", not(hasItem(resourceId)));
    }
}
