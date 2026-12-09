package dev.lagless.server.protocol;

import dev.lagless.sim.InputCmd;

/**
 * A client-to-server message that has already been parsed AND validated. Code past the
 * parser never sees raw JSON, so it can't forget to check something.
 */
public sealed interface ClientMessage {
    record Join(String name) implements ClientMessage {}

    record Input(InputCmd cmd) implements ClientMessage {}

    /** Echoed straight back as a pong so the client can measure round-trip time. */
    record Ping(double clientTime) implements ClientMessage {}
}
