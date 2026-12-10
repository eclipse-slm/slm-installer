package org.eclipse.slm.tests.stack;

import org.eclipse.slm.tests.utils.KeycloakUtil;
import io.restassured.RestAssured;
import io.restassured.common.mapper.TypeRef;
import io.restassured.http.ContentType;
import org.junit.jupiter.api.*;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.eclipse.slm.tests.stack.TestResourceSupport.resourceManagement;
import static org.eclipse.slm.tests.stack.TestResourceSupport.waitUntil;

/**
 * Creates a cluster of the given cluster capability on the test resources, scales it up and down by one member of
 * its scalable member type and removes it again.
 * <p>
 * Needs (sum of minNumber of all member types) + 1 test resources: the first ones become the initial members, the
 * last one is added and removed again. K3s and Docker Swarm: 3 + 1 + 1 = 5. With fewer TEST_RESOURCES the test is
 * skipped. Only resources and the cluster created by the test are changed or deleted.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
abstract class AbstractClusterCapabilityTest {

    private static final Duration CLUSTER_TIMEOUT = Duration.ofMinutes(20);

    private final String clusterTypeName;

    private final List<String> resourceIds = new ArrayList<>();
    private String clusterTypeId;
    private Map<String, String> initialMembers;
    private String scaleMemberResourceId;
    private String scaleMemberType;
    private String clusterId;

    protected AbstractClusterCapabilityTest(String clusterTypeName) {
        this.clusterTypeName = clusterTypeName;
    }

    @BeforeAll
    void checkPreconditions() {
        RestAssured.useRelaxedHTTPSValidation();
        RestAssured.enableLoggingOfRequestAndResponseIfValidationFails();

        var clusterType = resourceManagement()
                .get("/resources/clusters/types")
                .then().assertThat().statusCode(200)
                .extract().body().as(new TypeRef<List<Map<String, Object>>>(){})
                .stream().filter(t -> clusterTypeName.equals(t.get("name"))).findFirst()
                .orElseThrow(() -> new AssertionError("Cluster type '" + clusterTypeName + "' not available"));
        clusterTypeId = String.valueOf(clusterType.get("id"));

        @SuppressWarnings("unchecked")
        var memberTypes = (List<Map<String, Object>>) clusterType.get("clusterMemberTypes");
        var needed = memberTypes.stream().mapToInt(t -> ((Number) t.get("minNumber")).intValue()).sum() + 1;
        Assumptions.assumeTrue(TestConfig.testResourceList.size() >= needed,
                clusterTypeName + " cluster test needs " + needed + " TEST_RESOURCES, "
                        + TestConfig.testResourceList.size() + " configured");
        scaleMemberType = memberTypes.stream()
                .filter(t -> Boolean.TRUE.equals(t.get("scalable")))
                .map(t -> String.valueOf(t.get("name"))).findFirst()
                .orElseThrow(() -> new AssertionError("Cluster type '" + clusterTypeName + "' has no scalable member type"));

        for (var resource : TestConfig.testResourceList.subList(0, needed)) {
            resourceIds.add(TestResourceSupport.createResource(resource));
        }

        initialMembers = new LinkedHashMap<>();
        var next = 0;
        for (var memberType : memberTypes) {
            for (int i = 0; i < ((Number) memberType.get("minNumber")).intValue(); i++) {
                initialMembers.put(resourceIds.get(next++), String.valueOf(memberType.get("name")));
            }
        }
        scaleMemberResourceId = resourceIds.get(next);
    }

    @AfterAll
    void deleteResources() {
        for (var resourceId : resourceIds) {
            TestResourceSupport.deleteResource(resourceId);
        }
    }

    private Optional<Map<String, Object>> getOwnCluster() {
        var firstMember = initialMembers.keySet().iterator().next();
        return resourceManagement()
                .get("/resources/clusters")
                .then().assertThat().statusCode(200)
                .extract().body().as(new TypeRef<List<Map<String, Object>>>(){})
                .stream()
                .filter(c -> clusterId != null
                        ? clusterId.equals(String.valueOf(c.get("id")))
                        : ((Map<?, ?>) c.get("memberMapping")).containsKey(firstMember))
                .findFirst();
    }

    @SuppressWarnings("unchecked")
    private static String status(Map<String, Object> cluster) {
        return String.valueOf(((Map<String, Object>) cluster.get("capabilityService")).get("status"));
    }

    private Map<?, ?> memberMapping() {
        return (Map<?, ?>) getOwnCluster().orElseThrow().get("memberMapping");
    }

    private void waitForReady(String what) throws InterruptedException {
        waitUntil(what, CLUSTER_TIMEOUT, () -> {
            var status = status(getOwnCluster().orElseThrow());
            Assertions.assertNotEquals("FAILED", status, what + " failed");
            return "READY".equals(status);
        });
    }

    @Test
    @Order(20)
    @DisplayName("Create cluster")
    void createCluster() throws InterruptedException {
        var request = new LinkedHashMap<String, Object>();
        request.put("clusterTypeId", clusterTypeId);
        request.put("clusterMembers", initialMembers);
        request.put("fullPathOwnerGroupId", KeycloakUtil.getKeycloakFullPathUserGroupId());
        resourceManagement()
                .log().all()
                .contentType(ContentType.JSON)
                .body(request)
                .post("/resources/clusters")
                .then().assertThat().statusCode(200);

        waitUntil("Creation of the " + clusterTypeName + " cluster", Duration.ofMinutes(1),
                () -> getOwnCluster().isPresent());
        clusterId = String.valueOf(getOwnCluster().orElseThrow().get("id"));
        waitForReady("Install of the " + clusterTypeName + " cluster");
    }

    @Test
    @Order(30)
    @DisplayName("Scale up cluster")
    void scaleUp() throws InterruptedException {
        Assumptions.assumeTrue(clusterId != null, "Cluster not created");

        resourceManagement()
                .log().all()
                .queryParam("resourceId", scaleMemberResourceId)
                .post("/resources/clusters/" + clusterId + "/members")
                .then().assertThat().statusCode(200);

        waitUntil("Scale up of the " + clusterTypeName + " cluster", CLUSTER_TIMEOUT,
                () -> scaleMemberType.equals(memberMapping().get(scaleMemberResourceId)));
        waitForReady("Scale up of the " + clusterTypeName + " cluster");
    }

    @Test
    @Order(40)
    @DisplayName("Scale down cluster")
    void scaleDown() throws InterruptedException {
        Assumptions.assumeTrue(clusterId != null, "Cluster not created");
        Assumptions.assumeTrue(memberMapping().containsKey(scaleMemberResourceId), "Cluster not scaled up");

        resourceManagement()
                .log().all()
                .queryParam("resourceId", scaleMemberResourceId)
                .delete("/resources/clusters/" + clusterId + "/members")
                .then().assertThat().statusCode(200);

        waitUntil("Scale down of the " + clusterTypeName + " cluster", CLUSTER_TIMEOUT,
                () -> !memberMapping().containsKey(scaleMemberResourceId));
        waitForReady("Scale down of the " + clusterTypeName + " cluster");
    }

    @Test
    @Order(60)
    @DisplayName("Delete cluster")
    void deleteCluster() throws InterruptedException {
        Assumptions.assumeTrue(clusterId != null, "Cluster not created");

        resourceManagement()
                .log().all()
                .delete("/resources/clusters/" + clusterId)
                .then().assertThat().statusCode(200);

        waitUntil("Removal of the " + clusterTypeName + " cluster", CLUSTER_TIMEOUT, () -> getOwnCluster().isEmpty());
        clusterId = null;
    }
}
