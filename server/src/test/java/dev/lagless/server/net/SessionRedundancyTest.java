package dev.lagless.server.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.lagless.sim.InputCmd;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Input redundancy on the server: repeats are free and dropped, NEW commands are rate-limited. */
class SessionRedundancyTest {
    private static final long TICK_NANOS = 1_000_000_000L / 30;

    /** The last {@code n} commands ending at {@code newest}: what a client sends each tick. */
    private static List<InputCmd> window(int newest, int n) {
        List<InputCmd> out = new ArrayList<>();
        for (int s = Math.max(1, newest - n + 1); s <= newest; s++) out.add(new InputCmd(s, 0));
        return out;
    }

    private static List<Integer> seqs(Session.NewCommands n) {
        return n.accepted().stream().map(InputCmd::seq).toList();
    }

    @Test
    void repeatsAreDroppedSoEachCommandIsAcceptedOnce() {
        Session s = new Session(new EmbeddedChannel(), 0);
        List<Integer> all = new ArrayList<>();
        for (int seq = 1; seq <= 10; seq++) all.addAll(seqs(s.takeNewCommands(window(seq, 4), seq * TICK_NANOS)));
        assertEquals(List.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10), all);
    }

    @Test
    void aLostMessageIsRecoveredFromTheNextOne() {
        Session s = new Session(new EmbeddedChannel(), 0);
        s.takeNewCommands(window(5, 4), 0);
        // Messages carrying 6 and 7 as their newest commands are lost; 8 brings them along.
        assertEquals(List.of(6, 7, 8), seqs(s.takeNewCommands(window(8, 4), 3 * TICK_NANOS)));
    }

    @Test
    void sendingFourNewCommandsPerMessageIsNotASpeedHack() {
        // A cheater sends 4 brand-new commands in each of 30 messages/s: 120 commands/s.
        Session s = new Session(new EmbeddedChannel(), 0);
        int accepted = 0;
        int refused = 0;
        int seq = 0;
        for (int msg = 0; msg < 30 * 5; msg++) { // 5 seconds
            List<InputCmd> cmds = new ArrayList<>();
            for (int i = 0; i < 4; i++) cmds.add(new InputCmd(++seq, 0));
            Session.NewCommands n = s.takeNewCommands(cmds, msg * TICK_NANOS);
            accepted += n.accepted().size();
            refused += n.rateLimited();
        }
        // Capped by the per-COMMAND bucket: burst 16 + 32/s for 5 s, about 176, not 600.
        assertTrue(accepted <= Session.INPUT_BURST + Session.INPUT_RATE * 5 + 1, "accepted " + accepted);
        assertTrue(refused > 400);
    }

    @Test
    void refusedCommandsCanStillGetInLaterAsRepeats() {
        Session s = new Session(new EmbeddedChannel(), 0);
        // Drain the bucket in one go: 16 accepted, the rest of this burst refused.
        Session.NewCommands first = s.takeNewCommands(window(4, 4), 0);
        for (int seq = 8; seq <= 16; seq += 4) s.takeNewCommands(window(seq, 4), 0);
        Session.NewCommands over = s.takeNewCommands(window(20, 4), 0);
        assertEquals(4, first.accepted().size());
        assertEquals(4, over.rateLimited());
        // Refused commands are not marked as seen: a tick later one token has refilled, and when
        // seq 17 shows up again (as a repeat in the next message), it gets in.
        assertEquals(List.of(17), seqs(s.takeNewCommands(window(20, 4), TICK_NANOS)));
    }
}
