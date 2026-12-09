package org.eclipse.slm.tests.stack;

public class TestResource {
    String hostname;
    String ip;
    String username;
    String password;
    String privateKey;
    String publicKey = "";

    public TestResource() {
    }

    public TestResource(String hostname, String ip, String username, String password, String privateKey, String publicKey) {
        this(hostname, ip, username, password);
        this.privateKey = privateKey;
        this.publicKey = publicKey == null ? "" : publicKey;
    }

    /**
     * Credential data of the resource for platform-management: KEY_PAIR if a private key is configured, otherwise
     * USERNAME_PASSWORD. Holds a secret: never log a request with it.
     */
    public java.util.Map<String, Object> credentialData() {
        var data = new java.util.HashMap<String, Object>();
        if (this.privateKey != null && !this.privateKey.isBlank()) {
            data.put("credentialDataType", "KEY_PAIR");
            data.put("privateKey", this.privateKey);
            data.put("publicKey", this.publicKey);
        } else {
            data.put("credentialDataType", "USERNAME_PASSWORD");
            data.put("username", this.username);
            data.put("password", this.password);
        }
        return data;
    }

    /** Only the address and the user, never the secret. */
    @Override
    public String toString() {
        return this.username + "@" + this.hostname + " (" + this.ip + ")";
    }

    public TestResource(java.lang.String hostname, java.lang.String ip, java.lang.String username, java.lang.String password) {
        this.hostname = hostname;
        this.ip = ip;
        this.username = username;
        this.password = password;
    }

    public java.lang.String getHostname() {
        return hostname;
    }

    public void setHostname(java.lang.String hostname) {
        this.hostname = hostname;
    }

    public java.lang.String getIp() {
        return ip;
    }

    public void setIp(java.lang.String ip) {
        this.ip = ip;
    }

    public java.lang.String getUsername() {
        return username;
    }

    public void setUsername(java.lang.String username) {
        this.username = username;
    }

    public java.lang.String getPassword() {
        return password;
    }

    public void setPassword(java.lang.String password) {
        this.password = password;
    }

}
