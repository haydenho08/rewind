package dev.lagless.server.protocol;

/** A client sent something malformed or not allowed. */
public final class ProtocolException extends Exception {
    private static final long serialVersionUID = 1L;

    public ProtocolException(String message) {
        super(message);
    }
}
