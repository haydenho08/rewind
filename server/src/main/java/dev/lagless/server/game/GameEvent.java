package dev.lagless.server.game;

import dev.lagless.server.net.Session;
import dev.lagless.sim.InputCmd;

/**
 * Messages from the network threads to the game-loop thread. They are immutable records, so
 * once one is put on the queue no thread can change it: safe to hand across threads.
 */
public sealed interface GameEvent {
    Session session();

    record Join(Session session, String name) implements GameEvent {}

    record Input(Session session, InputCmd cmd) implements GameEvent {}

    record Leave(Session session) implements GameEvent {}

    /** The newest snapshot tick this client has decoded: its delta baseline (Stage 5). */
    record Ack(Session session, long tick) implements GameEvent {}
}
