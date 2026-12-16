package io.github.ryanputraa.mcpulse.protocol;

import java.io.IOException;

/** A server that could not be reached or answered with something we can't read. */
public class ProbeException extends IOException {
    private static final long serialVersionUID = 1L;

    public ProbeException(String message) {
        super(message);
    }

    public ProbeException(String message, Throwable cause) {
        super(message, cause);
    }
}
