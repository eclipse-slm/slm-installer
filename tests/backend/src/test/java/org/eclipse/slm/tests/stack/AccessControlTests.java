package org.eclipse.slm.tests.stack;

import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import org.eclipse.slm.tests.utils.KeycloakUtil;
import org.junit.jupiter.api.*;

import java.security.SecureRandom;
import java.util.*;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Access control between two non-admin users: owner group checks on create and the access checks of resources,
 * credentials, remote accesses and clusters. The default test user (fabos) is an admin and bypasses these checks, so
 * two non-admin users are created through platform-management (POST /users) and removed afterwards.
 *
 * <p>Roles: an agent, an operator (user A) and an approver share a device through a user group. The agent proposes a
 * change request that the others may or may not decide and execute, depending on their roles. The change request is
 * rejected at the end, nothing is deployed.
 */
@DisplayName("Access Control")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
public class AccessControlTests {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String SUFFIX = Integer.toHexString(RANDOM.nextInt(0x1000000));
    private static final Map<String, String> PASSWORDS = new HashMap<>();
    private static final String USER_A = "acctesta" + SUFFIX;
    private static final String USER_B = "acctestb" + SUFFIX;
    private static final String AGENT = "acctestagent" + SUFFIX;
    private static final String APPROVER = "acctestapprover" + SUFFIX;
    private static final Map<String, List<String>> ROLES = Map.of(
            USER_A, List.of("slm-operator"),
            USER_B, List.of("slm-operator"),
            AGENT, List.of("slm-agent"),
            APPROVER, List.of("slm-approver"));
    private static final String TEAM = "acctest" + SUFFIX;

    private static String tokenA;
    private static String tokenB;
    private static String groupA;
    private static String groupB;
    private static String resourceOfA;
    private static final String CREDENTIAL_OF_A = UUID.randomUUID().toString();
    private static String clusterOfA;
    private static String tokenAgent;
    private static String tokenApprover;
    private static String resourceOfTeam;
    private static String changeRequest;

    private static RequestSpecification rm(String token) {
        return given().relaxedHTTPSValidation().auth().preemptive().oauth2(token)
                .baseUri(TestConfig.RESOURCE_MANAGEMENT_BASE_URL).port(TestConfig.RESOURCE_MANAGEMENT_PORT)
                .basePath(TestConfig.RESOURCE_MANAGEMENT_BASE_PATH).contentType(ContentType.JSON);
    }

    private static RequestSpecification pm(String token) {
        return given().relaxedHTTPSValidation().auth().preemptive().oauth2(token)
                .baseUri(TestConfig.PLATFORM_MANAGEMENT_BASE_URL).port(TestConfig.PLATFORM_MANAGEMENT_PORT)
                .basePath(TestConfig.PLATFORM_MANAGEMENT_BASE_PATH).contentType(ContentType.JSON);
    }

    private static RequestSpecification sm(String token) {
        return given().relaxedHTTPSValidation().auth().preemptive().oauth2(token)
                .baseUri(TestConfig.SERVICE_MANAGEMENT_BASE_URL).port(TestConfig.SERVICE_MANAGEMENT_PORT)
                .basePath(TestConfig.SERVICE_MANAGEMENT_BASE_PATH).contentType(ContentType.JSON);
    }

    private static List<String> realmRoles(String token) {
        var roles = new ArrayList<String>();
        KeycloakUtil.getClaims(token).get("realm_access").get("roles").forEach(r -> roles.add(r.asString()));
        return roles;
    }

    private static String randomPassword() {
        var bytes = new byte[12];
        RANDOM.nextBytes(bytes);
        return "Pw-" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static Map<String, Object> resourceRequest(String hostname, String ip, String ownerGroup) {
        var nameplate = new HashMap<String, String>();
        for (var key : List.of("uriOfTheProduct", "manufacturerName", "manufacturerProductDesignation",
                "addressInformation", "serialNumber")) {
            nameplate.put(key, "N/A");
        }
        var request = new HashMap<String, Object>();
        request.put("resourceHostname", hostname);
        request.put("resourceIp", ip);
        request.put("fullPathOwnerGroupId", ownerGroup);
        request.put("digitalNameplateV3", nameplate);
        return request;
    }

    private static Map<String, Object> credentialRequest(String ownerGroup, String password) {
        var data = new HashMap<String, Object>();
        data.put("credentialDataType", "USERNAME_PASSWORD");
        data.put("username", "access-test");
        data.put("password", password);
        var credential = new HashMap<String, Object>();
        credential.put("id", CREDENTIAL_OF_A);
        credential.put("name", "access-test-" + SUFFIX);
        credential.put("scopesRaw", List.of("REMOTE_ACCESS"));
        credential.put("data", data);
        var request = new HashMap<String, Object>();
        request.put("credential", credential);
        request.put("entityLinks", List.of());
        request.put("fullPathOwnerGroupId", ownerGroup);
        return request;
    }

    @BeforeAll
    public static void createUsers() {
        // the Keycloak request spec of TestConfig relies on it, like the other test classes
        RestAssured.useRelaxedHTTPSValidation();
        var admin = KeycloakUtil.getKeycloakAccessToken();
        for (var username : ROLES.keySet()) {
            var password = randomPassword();
            PASSWORDS.put(username, password);
            var request = new HashMap<String, Object>();
            request.put("username", username);
            request.put("firstName", "Access");
            request.put("lastName", "Test");
            request.put("password", password);
            request.put("isPasswordTemporary", false);
            request.put("email", username + "@example.org");
            request.put("isAdmin", false);
            request.put("roles", ROLES.get(username));
            pm(admin).body(request).post("/users").then().statusCode(anyOf(is(200), is(201)));
        }
        // Before the tokens: they contain the groups of the users
        pm(admin).body(Map.of("name", TEAM, "description", "Access control test")).post("/user-groups")
                .then().statusCode(anyOf(is(200), is(201)));
        for (var username : List.of(USER_A, AGENT, APPROVER)) {
            pm(admin).put("/user-groups/" + TEAM + "/members/" + username).then().statusCode(anyOf(is(200), is(204)));
        }
        tokenAgent = KeycloakUtil.getKeycloakAccessToken(AGENT, PASSWORDS.get(AGENT));
        tokenApprover = KeycloakUtil.getKeycloakAccessToken(APPROVER, PASSWORDS.get(APPROVER));
        tokenA = KeycloakUtil.getKeycloakAccessToken(USER_A, PASSWORDS.get(USER_A));
        tokenB = KeycloakUtil.getKeycloakAccessToken(USER_B, PASSWORDS.get(USER_B));
        groupA = "/users/" + KeycloakUtil.getUserUuid(tokenA);
        groupB = "/users/" + KeycloakUtil.getUserUuid(tokenB);
    }

    @AfterAll
    public static void cleanUp() {
        var admin = KeycloakUtil.getKeycloakAccessToken();
        if (clusterOfA != null) {
            rm(tokenA).delete("/resources/clusters/" + clusterOfA);
        }
        if (resourceOfA != null) {
            rm(admin).delete("/resources/" + resourceOfA);
        }
        pm(tokenA).delete("/credentials/" + CREDENTIAL_OF_A);
        if (changeRequest != null) {
            // refused if it is already rejected
            sm(admin).post("/change-requests/" + changeRequest + "/withdraw");
            sm(admin).body(List.of(changeRequest)).post("/change-requests/archive");
        }
        if (resourceOfTeam != null) {
            rm(admin).delete("/resources/" + resourceOfTeam);
        }
        pm(admin).delete("/user-groups/" + TEAM);
        for (var username : ROLES.keySet()) {
            pm(admin).delete("/users/" + username);
        }
    }

    @Order(10)
    @Test
    @DisplayName("Users created via platform management are non-admin SLM users")
    public void usersAreNonAdminSlmUsers() {
        var claims = KeycloakUtil.getClaims(tokenA);
        var groups = new ArrayList<String>();
        claims.get("groups").forEach(g -> groups.add(g.asString()));
        var roles = new ArrayList<String>();
        claims.get("realm_access").get("roles").forEach(r -> roles.add(r.asString()));
        assertTrue(groups.contains(groupA), "groups claim " + groups + " lacks " + groupA);
        assertTrue(roles.contains("slm-user"), "realm roles " + roles + " lack slm-user");
        assertFalse(roles.contains("slm-admin"), "realm roles " + roles + " contain slm-admin");
    }

    @Order(20)
    @Test
    @DisplayName("A user creates a resource for the own group")
    public void createResourceForOwnGroup() {
        resourceOfA = rm(tokenA).body(resourceRequest("access-test-a-" + SUFFIX, "192.0.2.10", groupA))
                .post("/resources").then().statusCode(201).extract().body().asString().replace("\"", "");
    }

    @Order(30)
    @Test
    @DisplayName("A user cannot create a resource for a foreign group")
    public void createResourceForForeignGroupIsForbidden() {
        rm(tokenA).body(resourceRequest("access-test-x-" + SUFFIX, "192.0.2.11", groupB))
                .post("/resources").then().statusCode(403);
    }

    @Order(40)
    @Test
    @DisplayName("A user does not see the resources of another user")
    public void foreignResourceIsNotListed() {
        rm(tokenB).get("/resources").then().statusCode(200).body("id", not(hasItem(resourceOfA)));
    }

    @Order(50)
    @Test
    @DisplayName("A user cannot overwrite the credential of another user")
    public void foreignCredentialCannotBeOverwritten() {
        pm(tokenA).body(credentialRequest(groupA, randomPassword()))
                .put("/credentials/" + CREDENTIAL_OF_A).then().statusCode(200);
        pm(tokenB).body(credentialRequest(groupB, randomPassword()))
                .put("/credentials/" + CREDENTIAL_OF_A).then().statusCode(anyOf(is(403), is(404)));
    }

    @Order(60)
    @Test
    @DisplayName("A user cannot add a remote access to the resource of another user")
    public void remoteAccessToForeignResourceIsRejected() {
        var request = new HashMap<String, Object>();
        request.put("fullPathOwnerGroupId", groupB);
        request.put("credentialId", CREDENTIAL_OF_A);
        request.put("username", "access-test");
        request.put("connectionPort", 22);
        request.put("connectionType", "ssh");
        rm(tokenB).body(request).post("/resources/" + resourceOfA + "/remote-access")
                .then().statusCode(anyOf(is(403), is(404)));
    }

    @Order(70)
    @Test
    @DisplayName("A user does not see, read or delete the clusters of another user")
    public void foreignClusterIsNotAccessible() {
        List<String> typeIds = rm(tokenA).get("/resources/clusters/types").then().statusCode(200)
                .extract().jsonPath().getList("id");
        Assumptions.assumeFalse(typeIds.isEmpty(), "no cluster capability installed");

        var request = new HashMap<String, Object>();
        request.put("clusterTypeId", typeIds.get(0));
        request.put("skipInstall", true);
        rm(tokenA).body(request).post("/resources/clusters").then().statusCode(anyOf(is(200), is(201)));
        List<String> clustersOfA = rm(tokenA).get("/resources/clusters").then().statusCode(200)
                .extract().jsonPath().getList("id");
        assertEquals(1, clustersOfA.size(), "clusters of A: " + clustersOfA);
        clusterOfA = clustersOfA.get(0);

        rm(tokenB).get("/resources/clusters").then().statusCode(200).body("id", not(hasItem(clusterOfA)));
        rm(tokenB).get("/resources/clusters/" + clusterOfA + "/members").then().statusCode(anyOf(is(403), is(404)));
        rm(tokenB).delete("/resources/clusters/" + clusterOfA).then().statusCode(anyOf(is(403), is(404)));
        rm(KeycloakUtil.getKeycloakAccessToken()).get("/resources/clusters").then().statusCode(200)
                .body("id", hasItem(clusterOfA));
    }

    @Order(100)
    @Test
    @DisplayName("Users have exactly the roles they were created with")
    public void usersHaveOnlyTheirRoles() {
        var managed = List.of("slm-admin", "slm-approver", "slm-operator", "slm-agent", "slm-device");
        var tokens = Map.of(USER_A, tokenA, USER_B, tokenB, AGENT, tokenAgent, APPROVER, tokenApprover);
        tokens.forEach((username, token) -> {
            var roles = realmRoles(token);
            assertTrue(roles.containsAll(List.of("slm-user", "basyx-write")), username + ": " + roles);
            assertEquals(ROLES.get(username), roles.stream().filter(managed::contains).toList(), username);
        });
    }

    @Order(110)
    @Test
    @DisplayName("An agent proposes a change request")
    public void agentProposesChangeRequest() {
        List<Map<String, Object>> offerings = sm(tokenAgent).get("/services/offerings?withImage=false")
                .then().statusCode(200).extract().jsonPath().getList("$");
        var offering = offerings.stream()
                .filter(o -> o.get("versions") instanceof List<?> versions && !versions.isEmpty()).findFirst();
        Assumptions.assumeTrue(offering.isPresent(), "no service offering with a version");
        var version = (Map<?, ?>) ((List<?>) offering.get().get("versions")).get(0);

        resourceOfTeam = rm(tokenA).body(resourceRequest("access-test-team-" + SUFFIX, "192.0.2.12", "/userGroups/" + TEAM))
                .post("/resources").then().statusCode(201).extract().body().asString().replace("\"", "");

        var request = new HashMap<String, Object>();
        request.put("title", "Access control test " + SUFFIX);
        request.put("action", "DEPLOY");
        request.put("targetResourceId", resourceOfTeam);
        request.put("deploymentCapabilityServiceId", UUID.randomUUID().toString());
        request.put("serviceOfferingId", offering.get().get("id"));
        request.put("toVersionId", version.get("id"));
        request.put("riskClass", 1);
        changeRequest = sm(tokenAgent).body(request).post("/change-requests").then().statusCode(201)
                .body("state", is("SUBMITTED")).body("requester.type", is("AGENT")).extract().path("id");

        // Emergency changes skip the approval: administrators only
        for (var token : List.of(tokenAgent, tokenA, tokenApprover)) {
            sm(token).body(request).post("/change-requests/emergency").then().statusCode(403);
        }
    }

    @Order(120)
    @Test
    @DisplayName("An agent neither decides nor executes a change request")
    public void agentCannotDecideOrExecute() {
        Assumptions.assumeTrue(changeRequest != null, "no change request");
        for (var operation : List.of("approve", "reject", "execute")) {
            sm(tokenAgent).post("/change-requests/" + changeRequest + "/" + operation).then().statusCode(403);
        }
    }

    @Order(130)
    @Test
    @DisplayName("An operator executes but does not approve, an approver approves but does not execute")
    public void operatorAndApproverHaveDifferentRights() {
        Assumptions.assumeTrue(changeRequest != null, "no change request");
        var path = "/change-requests/" + changeRequest;
        sm(tokenA).post(path + "/approve").then().statusCode(403);
        // The operator may execute, but the change request is not approved
        sm(tokenA).post(path + "/execute").then().statusCode(409);
        sm(tokenApprover).post(path + "/execute").then().statusCode(403);
        // Users without access to the device do not see the change request
        sm(tokenB).get(path).then().statusCode(404);

        sm(tokenApprover).body(Map.of("comment", "Access control test")).post(path + "/reject")
                .then().statusCode(200).body("state", is("REJECTED"));
    }

    @Order(140)
    @Test
    @DisplayName("Only administrators change the roles of users")
    public void onlyAdministratorsChangeRoles() {
        var admin = KeycloakUtil.getKeycloakAccessToken();
        var body = Map.of("roles", List.of("slm-operator", "slm-approver"));
        for (var token : List.of(tokenA, tokenAgent, tokenApprover)) {
            pm(token).body(body).put("/users/" + USER_B + "/roles").then().statusCode(403);
        }
        pm(admin).body(body).put("/users/" + USER_B + "/roles").then().statusCode(200)
                .body("$", containsInAnyOrder("slm-operator", "slm-approver"));
        assertTrue(realmRoles(KeycloakUtil.getKeycloakAccessToken(USER_B, PASSWORDS.get(USER_B)))
                .contains("slm-approver"));

        pm(admin).body(Map.of("roles", List.of())).put("/users/" + USER_B + "/roles").then().statusCode(200)
                .body("$", empty());
        var rolesAfterwards = realmRoles(KeycloakUtil.getKeycloakAccessToken(USER_B, PASSWORDS.get(USER_B)));
        assertFalse(rolesAfterwards.contains("slm-operator"), "roles " + rolesAfterwards);
    }

    @Order(150)
    @Test
    @DisplayName("Roles that exclude each other, internal roles and the own admin role are refused")
    public void invalidRoleChangesAreRefused() {
        var admin = KeycloakUtil.getKeycloakAccessToken();
        for (var roles : List.of(List.of("slm-agent", "slm-approver"), List.of("slm-device", "slm-admin"),
                List.of("slm-system"))) {
            pm(admin).body(Map.of("roles", roles)).put("/users/" + USER_B + "/roles").then().statusCode(400);
        }
        pm(admin).body(Map.of("roles", List.of("slm-operator")))
                .put("/users/" + TestConfig.KEYCLOAK_USERNAME + "/roles").then().statusCode(409);
    }
}
