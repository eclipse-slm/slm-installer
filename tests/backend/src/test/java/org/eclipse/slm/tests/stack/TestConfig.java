package org.eclipse.slm.tests.stack;

import io.restassured.builder.RequestSpecBuilder;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public class TestConfig {

    // Common
    public static final String DOCKER_HOST = System.getenv().getOrDefault("DOCKER_HOST", "tcp://localhost:2375");
    public static final String HOST = System.getenv().getOrDefault("TARGET_HOST", "slm.dev-vm.local");

    /// Keycloak
    public static final String KEYCLOAK_REALM = System.getenv().getOrDefault("KEYCLOAK_REALM", "fabos");
    public static final String KEYCLOAK_USERNAME = System.getenv().getOrDefault("KEYCLOAK_USERNAME", "fabos");
    public static final String KEYCLOAK_PASSWORD = System.getenv().getOrDefault("KEYCLOAK_PASSWORD", "password");
    public static final int KEYCLOAK_PORT = Integer.parseInt(System.getenv().getOrDefault("KEYCLOAK_PORT", "443"));
    public static final String KEYCLOAK_BASE_URL =  "https://" + TestConfig.HOST;
    public static final RequestSpecification KEYCLOAK_SERVICE_SPEC = new RequestSpecBuilder()
                .setContentType(ContentType.URLENC)
            .setBaseUri("https://" + TestConfig.HOST)
            .setPort(TestConfig.KEYCLOAK_PORT)
            .setBasePath("/auth/realms/" + KEYCLOAK_REALM)
            .build();

    // Deployment capability "Dummy" used by DcDummyTest; the default installation does not import it, so the test
    // imports it from its repository when it is missing (like the capabilities init file of the resource management)
    public static final String DUMMY_CAPABILITY_REPOSITORY_URL = System.getenv().getOrDefault("DUMMY_CAPABILITY_REPOSITORY_URL", "https://github.com/eclipse-slm/slm-dc-dummy");
    public static final String DUMMY_CAPABILITY_REF = System.getenv().getOrDefault("DUMMY_CAPABILITY_REF", "2.0.0");

    // Test resources (devices the tests register and, in the Dc*Test classes, connect to via SSH):
    // TEST_RESOURCES      comma separated list of "ip" or "hostname=ip"
    // TEST_RESOURCE_USERNAME  SSH user (default root)
    // TEST_RESOURCE_PASSWORD  password of the SSH user, or
    // TEST_RESOURCE_PRIVATE_KEY_FILE  private key file of the SSH user (public key: <file>.pub if present)
    // Without TEST_RESOURCES five placeholder resources are used: enough for the tests that only register resources.
    public static List<TestResource> testResourceList = loadTestResources();

    static List<TestResource> loadTestResources() {
        var env = System.getenv();
        var username = env.getOrDefault("TEST_RESOURCE_USERNAME", "root");
        var password = env.getOrDefault("TEST_RESOURCE_PASSWORD", "password");
        var keyFile = env.get("TEST_RESOURCE_PRIVATE_KEY_FILE");
        String privateKey = null;
        String publicKey = "";
        if (keyFile != null && !keyFile.isBlank()) {
            try {
                privateKey = Files.readString(Path.of(keyFile));
                var publicKeyFile = Path.of(keyFile + ".pub");
                if (Files.exists(publicKeyFile)) {
                    publicKey = Files.readString(publicKeyFile).strip();
                }
            } catch (IOException e) {
                throw new UncheckedIOException("TEST_RESOURCE_PRIVATE_KEY_FILE cannot be read", e);
            }
        }
        var entries = env.getOrDefault("TEST_RESOURCES",
                "192.168.0.150,192.168.0.151,192.168.0.152,192.168.0.153,192.168.0.154");
        var resources = new ArrayList<TestResource>();
        for (var entry : entries.split(",")) {
            entry = entry.strip();
            if (entry.isEmpty()) {
                continue;
            }
            var parts = entry.split("=", 2);
            var hostname = parts.length == 2 ? parts[0].strip() : entry;
            var ip = parts.length == 2 ? parts[1].strip() : entry;
            resources.add(new TestResource(hostname, ip, username, password, privateKey, publicKey));
        }
        return resources;
    }

    // Consul
    public static final int CONSUL_PORT = Integer.parseInt(System.getenv().getOrDefault("CONSUL_PORT", "8500"));
    public static final String CONSUL_BASE_URL =  "http://" + TestConfig.HOST;

    // Vault
    public static final int VAULT_PORT = Integer.parseInt(System.getenv().getOrDefault("VAULT_PORT", "8200"));
    public static final String VAULT_BASE_URL =  "http://" + TestConfig.HOST;

    // Platform Management
    public static final int PLATFORM_MANAGEMENT_PORT = Integer.parseInt(System.getenv().getOrDefault("PLATFORM_MANAGEMENT_PORT", "443"));
    public static final String PLATFORM_MANAGEMENT_BASE_URL =  "https://" + TestConfig.HOST;
    public static final String PLATFORM_MANAGEMENT_BASE_PATH = "/platform-management";

    // Notification Service
    public static final int NOTIFICATION_SERVICE_PORT = Integer.parseInt(System.getenv().getOrDefault("NOTIFICATION_SERVICE_PORT", "443"));
    public static final String NOTIFICATION_SERVICE_BASE_URL =  "https://" + TestConfig.HOST;
    public static final String NOTIFICATION_SERVICE_BASE_PATH = "/notification-service";

    // Resource Management
    public static final int RESOURCE_MANAGEMENT_PORT = Integer.parseInt(System.getenv().getOrDefault("RESOURCE_MANAGEMENT_PORT", "443"));
    public static final String RESOURCE_MANAGEMENT_BASE_URL =  "https://" + TestConfig.HOST;
    public static final String RESOURCE_MANAGEMENT_BASE_PATH = "/resource-management";

    // Service Management
    public static final int SERVICE_MANAGEMENT_PORT = Integer.parseInt(System.getenv().getOrDefault("SERVICE_MAnAGEMENT_PORT", "443"));
    public static final String SERVICE_MANAGEMENT_BASE_URL =  "https://" + TestConfig.HOST;
    public static final String SERVICE_MANAGEMENT_BASE_PATH = "/service-management";

    // Test Service Vendor
    public static final TestServiceVendor TEST_SERVICE_VENDOR =  new TestServiceVendor("fabos");
}
