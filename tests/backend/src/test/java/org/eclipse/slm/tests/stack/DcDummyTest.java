package org.eclipse.slm.tests.stack;

import org.eclipse.slm.tests.utils.KeycloakUtil;
import io.restassured.RestAssured;
import io.restassured.common.mapper.TypeRef;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;

/**
 * Installs the Dummy deployment capability on the first test resource and deploys / undeploys a service on it.
 * The Dummy playbooks only run a debug task, so the test needs no container runtime on the resource.
 * <p>
 * The test only touches what it creates itself (resources, capability service, service offering, service instance),
 * so it can run against an instance that already holds other resources and services.
 */
@DisplayName("Dummy Deployment Capability")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
public class DcDummyTest {

    private static final String DUMMY_CAPABILITY_NAME = "Dummy";
    private static final Duration CAPABILITY_TIMEOUT = Duration.ofMinutes(5);
    private static final Duration SERVICE_TIMEOUT = Duration.ofMinutes(5);
    private static final Duration POLL_INTERVAL = Duration.ofSeconds(5);

    // State shared between the ordered test methods: only these objects are changed or deleted
    private static final Map<String, String> createdResourceIdsByIp = new LinkedHashMap<>();
    private static String capabilityId;
    private static String capabilityServiceId;
    private static String serviceOfferingId;
    private static String serviceOfferingVersionId;
    private static String serviceInstanceId;

    @BeforeAll
    public static void init()
    {
        RestAssured.baseURI = TestConfig.RESOURCE_MANAGEMENT_BASE_URL;
        RestAssured.port = TestConfig.RESOURCE_MANAGEMENT_PORT;
        RestAssured.basePath = TestConfig.RESOURCE_MANAGEMENT_BASE_PATH;
        RestAssured.enableLoggingOfRequestAndResponseIfValidationFails();
        RestAssured.useRelaxedHTTPSValidation();
    }

    public static Stream<TestResource> getTestResources() {
        return TestConfig.testResourceList.stream();
    }

    private static RequestSpecification serviceManagement() {
        return given()
                .baseUri(TestConfig.SERVICE_MANAGEMENT_BASE_URL)
                .port(TestConfig.SERVICE_MANAGEMENT_PORT)
                .basePath(TestConfig.SERVICE_MANAGEMENT_BASE_PATH)
                .auth().preemptive().oauth2(KeycloakUtil.getKeycloakAccessToken());
    }

    private static RequestSpecification resourceManagement() {
        return given().auth().preemptive().oauth2(KeycloakUtil.getKeycloakAccessToken());
    }

    private static void waitUntil(String what, Duration timeout, BooleanSupplier condition) throws InterruptedException {
        var deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(POLL_INTERVAL.toMillis());
        }
        Assertions.fail(what + " timed out after " + timeout);
    }

    private static String firstResourceId() {
        var ip = TestConfig.testResourceList.get(0).ip;
        var resourceId = createdResourceIdsByIp.get(ip);
        Assumptions.assumeTrue(resourceId != null, "Resource " + ip + " was not created by this test");
        return resourceId;
    }

    private static List<Map<String, Object>> getCapabilityServices(String resourceId) {
        return resourceManagement()
                .get("/resources/" + resourceId + "/capabilities/services")
                .then()
                .assertThat().statusCode(200).extract().body().as(new TypeRef<List<Map<String, Object>>>(){});
    }

    private static List<Map<String, Object>> getServiceInstances() {
        return serviceManagement()
                .get("/services/instances")
                .then()
                .assertThat().statusCode(200).extract().body().as(new TypeRef<List<Map<String, Object>>>(){});
    }

    private static String getDummyCapabilityId() {
        Object id = resourceManagement()
                .get("/resources/capabilities")
                .then()
                .assertThat().statusCode(200).extract().body().path("find{ it.name == '" + DUMMY_CAPABILITY_NAME + "' }.id");
        return id == null ? null : id.toString();
    }

    @Order(5)
    @Test
    @DisplayName("Provide Dummy deployment capability")
    public void provideDummyDeploymentCapability() {
        capabilityId = getDummyCapabilityId();
        if (capabilityId != null) {
            return;
        }

        // The default installation does not import the Dummy capability: import it from its repository
        var importRequest = new HashMap<String, Object>();
        importRequest.put("repositoryUrl", TestConfig.DUMMY_CAPABILITY_REPOSITORY_URL);
        importRequest.put("branch", TestConfig.DUMMY_CAPABILITY_REF);
        var capability = resourceManagement()
                .log().all()
                .contentType(ContentType.JSON)
                .body(importRequest)
                .post("/resources/capabilities/import-from-git")
                .then()
                .assertThat().statusCode(200)
                .extract().body().as(new TypeRef<Map<String, Object>>(){});

        resourceManagement()
                .log().all()
                .contentType(ContentType.JSON)
                .body(capability)
                .post("/resources/capabilities")
                .then()
                .assertThat().statusCode(anyOf(is(200), is(201)));

        capabilityId = getDummyCapabilityId();
        Assertions.assertNotNull(capabilityId, "Capability '" + DUMMY_CAPABILITY_NAME + "' not found after the import");
    }

    @Order(10)
    @ParameterizedTest
    @MethodSource("getTestResources")
    @DisplayName("Add resource")
    public void addResource(TestResource testResource) {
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
        createdResourceIdsByIp.put(testResource.ip, resourceId);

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
    }

    @Order(20)
    @Test
    @DisplayName("Install deployment capability on resource")
    public void addDummyDeploymentCapability() throws InterruptedException {
        var resourceId = firstResourceId();
        Assumptions.assumeTrue(capabilityId != null, "Dummy capability not available");

        resourceManagement()
                .log().all()
                .queryParam("capabilityId", capabilityId)
                .queryParam("fullPathOwnerGroupId", KeycloakUtil.getKeycloakFullPathUserGroupId())
                .contentType(ContentType.JSON)
                .body(new HashMap<String, String>())
                .put("/resources/" + resourceId + "/capabilities")
                .then()
                .assertThat().statusCode(200);

        waitUntil("Install of the Dummy capability", CAPABILITY_TIMEOUT, () -> {
            var service = getCapabilityServices(resourceId).stream()
                    .filter(s -> capabilityId.equals(String.valueOf(s.get("capabilityId"))))
                    .findFirst();
            if (service.isEmpty()) {
                return false;
            }
            var status = String.valueOf(service.get().get("status"));
            Assertions.assertNotEquals("FAILED", status, "Install of the Dummy capability failed");
            if ("READY".equals(status)) {
                capabilityServiceId = String.valueOf(service.get().get("id"));
                return true;
            }
            return false;
        });
    }

    @Order(30)
    @Test
    @DisplayName("Create Service Offering")
    public void createServiceOffering() {
        var serviceVendorCount = serviceManagement()
                .get("/services/vendors")
                .then().assertThat().statusCode(200)
                .extract().body().as(new TypeRef<List<Object>>(){}).size();
        if (serviceVendorCount == 0) {
            serviceManagement()
                    .log().all()
                    .contentType(ContentType.JSON)
                    .body(TestConfig.TEST_SERVICE_VENDOR)
                    .post("/services/vendors/")
                    .then().assertThat().statusCode(200);
        }
        var serviceVendorId = serviceManagement()
                .get("/services/vendors")
                .then().assertThat().statusCode(200).body("$", hasSize(greaterThanOrEqualTo(1)))
                .extract().body().path("[0].id").toString();

        // Own offering with a unique name; the Dummy capability supports DOCKER_CONTAINER, its playbooks ignore the image
        var offering = new HashMap<String, Object>();
        offering.put("name", "DcDummyTest " + UUID.randomUUID().toString().substring(0, 8));
        offering.put("description", "Service offering of the system test DcDummyTest");
        offering.put("shortDescription", "DcDummyTest");
        offering.put("serviceCategoryId", 1);
        offering.put("serviceVendorId", serviceVendorId);
        serviceOfferingId = serviceManagement()
                .log().all()
                .contentType(ContentType.JSON)
                .body(offering)
                .post("/services/offerings")
                .then().assertThat().statusCode(anyOf(is(200), is(201)))
                .extract().body().path("serviceOfferingId").toString();

        var deploymentDefinition = new HashMap<String, Object>();
        deploymentDefinition.put("deploymentType", "DOCKER_CONTAINER");
        deploymentDefinition.put("imageRepository", "dummy");
        deploymentDefinition.put("imageTag", "latest");
        var version = new HashMap<String, Object>();
        version.put("serviceOfferingId", serviceOfferingId);
        version.put("version", "1.0.0");
        version.put("deploymentDefinition", deploymentDefinition);
        serviceOfferingVersionId = serviceManagement()
                .log().all()
                .contentType(ContentType.JSON)
                .body(version)
                .post("/services/offerings/" + serviceOfferingId + "/versions")
                .then().assertThat().statusCode(anyOf(is(200), is(201)))
                .extract().body().path("serviceOfferingVersionId").toString();
    }

    @Order(40)
    @Test
    @DisplayName("Deploy Service")
    public void deployService() throws InterruptedException {
        var resourceId = firstResourceId();
        Assumptions.assumeTrue(capabilityServiceId != null, "Dummy capability not installed");
        Assumptions.assumeTrue(serviceOfferingVersionId != null, "Service offering not created");

        var serviceOrder = new HashMap<String, Object>();
        serviceOrder.put("serviceOptionValues", List.of());
        serviceOrder.put("deploymentCapabilityServiceId", capabilityServiceId);
        serviceManagement()
                .log().all()
                .contentType(ContentType.JSON)
                .body(serviceOrder)
                .post("/services/offerings/" + serviceOfferingId + "/versions/" + serviceOfferingVersionId + "/order")
                .then()
                .assertThat().statusCode(200);

        waitUntil("Deployment of the service", SERVICE_TIMEOUT, () -> {
            var instance = getServiceInstances().stream()
                    .filter(i -> serviceOfferingVersionId.equals(String.valueOf(i.get("serviceOfferingVersionId"))))
                    .findFirst();
            instance.ifPresent(i -> {
                Assertions.assertEquals(resourceId, String.valueOf(i.get("resourceId")),
                        "Service instance runs on another resource");
                serviceInstanceId = String.valueOf(i.get("id"));
            });
            return instance.isPresent();
        });
    }

    @Order(50)
    @Test
    @DisplayName("Undeploy dummy service")
    public void undeployService() throws InterruptedException {
        Assumptions.assumeTrue(serviceInstanceId != null, "Service not deployed");

        serviceManagement()
                .log().all()
                .delete("/services/instances/" + serviceInstanceId)
                .then().assertThat().statusCode(200);

        waitUntil("Undeployment of the service", SERVICE_TIMEOUT, () -> getServiceInstances().stream()
                .noneMatch(i -> serviceInstanceId.equals(String.valueOf(i.get("id")))));
        serviceInstanceId = null;
    }

    @Order(60)
    @Test
    @DisplayName("Remove Dummy deployment capability")
    public void removeDummyDeploymentCapability() throws InterruptedException {
        var resourceId = firstResourceId();
        Assumptions.assumeTrue(capabilityServiceId != null, "Dummy capability not installed");

        resourceManagement()
                .log().all()
                .queryParam("capabilityId", capabilityId)
                .delete("/resources/" + resourceId + "/capabilities")
                .then()
                .assertThat().statusCode(200);

        waitUntil("Uninstall of the Dummy capability", CAPABILITY_TIMEOUT, () -> getCapabilityServices(resourceId)
                .stream().noneMatch(s -> capabilityServiceId.equals(String.valueOf(s.get("id")))));
        capabilityServiceId = null;
    }

    @Order(65)
    @Test
    @DisplayName("Delete Service Offering")
    public void deleteServiceOffering() {
        Assumptions.assumeTrue(serviceOfferingId != null, "Service offering not created");

        serviceManagement()
                .log().all()
                .delete("/services/offerings/" + serviceOfferingId)
                .then().assertThat().statusCode(200);
        serviceOfferingId = null;
        serviceOfferingVersionId = null;
    }

    @Order(70)
    @ParameterizedTest
    @MethodSource("getTestResources")
    @DisplayName("Delete resource")
    public void deleteResource(TestResource testResource) {
        var resourceId = createdResourceIdsByIp.get(testResource.ip);
        Assumptions.assumeTrue(resourceId != null, "Resource " + testResource.ip + " was not created by this test");

        resourceManagement()
                .log().all()
                .delete("/resources/" + resourceId)
                .then()
                .assertThat().statusCode(200);
        createdResourceIdsByIp.remove(testResource.ip);

        resourceManagement()
                .get("/resources")
                .then()
                .assertThat().statusCode(200).body("id", not(hasItem(resourceId)));
    }
}
