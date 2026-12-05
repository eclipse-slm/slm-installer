package org.eclipse.slm.tests.utils;

public class KeycloakAuthException extends RuntimeException {

    public KeycloakAuthException(String message) {
        super(message);
    }

    public KeycloakAuthException(String message, Throwable cause) {
        super(message, cause);
    }

}
