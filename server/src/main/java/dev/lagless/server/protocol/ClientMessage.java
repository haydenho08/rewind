package dev.lagless.server.protocol;

import dev.lagless.sim.InputCmd;
import java.util.List;

/**
 * A client-to-server message that has already been parsed AND validated. Code past the
 * parser never sees raw JSON, so it can't forget to check something.
 */
public sealed interface ClientMessage {
    /** {@code room} is the room asked for, or 0 for "put me anywhere". */
    record Join(String name, int room) implements ClientMessage {}

    /**
     * One or more input commands, oldest first, seqs strictly increasing. The last one is new;
     * the others are copies of recently sent commands (input redundancy, like Valve's
     * cl_cmdbackup), so a lost message costs nothing as long as a later one arrives.
     * {@code ackTick} is the newest snapshot the client has decoded: the baseline the server
     * may delta-compress the next snapshots against (0 = none yet).
     */
    record Input(List<InputCmd> cmds, long ackTick) implements ClientMessage {
        public Input {
            cmds = List.copyOf(cmds);
        }
    }

    /** Echoed straight back as a pong so the client can measure round-trip time. */
    record Ping(double clientTime) implements ClientMessage {}
}
