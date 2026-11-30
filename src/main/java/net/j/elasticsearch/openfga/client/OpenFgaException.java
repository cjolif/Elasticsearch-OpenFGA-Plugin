package net.j.elasticsearch.openfga.client;

/**
 * Exception for OpenFGA-related errors
 */
public class OpenFgaException extends Exception {

    public OpenFgaException(String message) {
        super(message);
    }

    public OpenFgaException(String message, Throwable cause) {
        super(message, cause);
    }
}
