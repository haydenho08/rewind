package dev.lagless.server.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.lagless.sim.InputCmd;
import dev.lagless.sim.Keys;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class InputCodecTest {
    @Test
    void roundTripsRedundantCommandsAndTheAck() throws Exception {
        List<InputCmd> cmds = List.of(
                new InputCmd(41, Keys.UP),
                new InputCmd(42, Keys.UP | Keys.FIRE, (float) 1.25, 812.4375),
                new InputCmd(43, Keys.FIRE, (float) -2.5, Double.NaN));
        ClientMessage.Input in = InputCodec.decode(InputCodec.encode(9001, cmds));
        assertEquals(9001, in.ackTick());
        assertEquals(cmds, in.cmds(), "aim survives exactly because the client rounds it to float32 first");
        assertFalse(in.cmds().get(2).hasViewTick());
    }

    @Test
    void isCompact() {
        // Movement only: 6 header bytes + 5 per command. 4 redundant commands = 26 bytes
        // (the JSON equivalent was about 114).
        List<InputCmd> four = List.of(new InputCmd(1, 1), new InputCmd(2, 1), new InputCmd(3, 1), new InputCmd(4, 1));
        assertEquals(26, InputCodec.encode(7, four).length);
    }

    @Test
    void piRoundedToFloatIsAllowed() throws Exception {
        // atan2 can return exactly pi; as a float32 that's 3.1415927 > Math.PI.
        ClientMessage.Input in = InputCodec.decode(InputCodec.encode(0, List.of(new InputCmd(1, Keys.FIRE, (float) Math.PI, Double.NaN))));
        assertTrue(in.cmds().get(0).aim() > Math.PI);
    }

    /** Builds a raw message so we can send things our own encoder would never produce. */
    private static byte[] raw(Consumer<ByteBuffer> body) {
        ByteBuffer b = ByteBuffer.allocate(256);
        body.accept(b);
        byte[] out = new byte[b.position()];
        b.flip().get(out);
        return out;
    }

    private static void rejects(String why, byte[] msg) {
        assertThrows(ProtocolException.class, () -> InputCodec.decode(msg), why);
    }

    @Test
    void rejectsHostileMessages() {
        rejects("empty", new byte[0]);
        rejects("wrong type", raw(b -> b.put((byte) 9).putInt(0).put((byte) 1).putInt(1).put((byte) 0)));
        rejects("truncated header", raw(b -> b.put((byte) Wire.INPUT).putShort((short) 0)));
        rejects("zero commands", raw(b -> b.put((byte) Wire.INPUT).putInt(0).put((byte) 0)));
        rejects("five commands", raw(b -> {
            b.put((byte) Wire.INPUT).putInt(0).put((byte) 5);
            for (int i = 1; i <= 5; i++) b.putInt(i).put((byte) 0);
        }));
        rejects("count says 2, only 1 present", raw(b -> b.put((byte) Wire.INPUT).putInt(0).put((byte) 2).putInt(1).put((byte) 0)));
        rejects("seq 0", raw(b -> b.put((byte) Wire.INPUT).putInt(0).put((byte) 1).putInt(0).put((byte) 0)));
        rejects("negative seq", raw(b -> b.put((byte) Wire.INPUT).putInt(0).put((byte) 1).putInt(-5).put((byte) 0)));
        rejects("unknown key bit", raw(b -> b.put((byte) Wire.INPUT).putInt(0).put((byte) 1).putInt(1).put((byte) 32)));
        rejects("seqs not increasing", raw(b -> b.put((byte) Wire.INPUT).putInt(0).put((byte) 2).putInt(3).put((byte) 0).putInt(3).put((byte) 0)));
        rejects("fire without aim", raw(b -> b.put((byte) Wire.INPUT).putInt(0).put((byte) 1).putInt(1).put((byte) Keys.FIRE)));
        rejects("aim NaN", raw(b -> b.put((byte) Wire.INPUT).putInt(0).put((byte) 1).putInt(1).put((byte) Keys.FIRE).putFloat(Float.NaN).put((byte) 0)));
        rejects("aim 4", raw(b -> b.put((byte) Wire.INPUT).putInt(0).put((byte) 1).putInt(1).put((byte) Keys.FIRE).putFloat(4f).put((byte) 0)));
        rejects("view flag 2", raw(b -> b.put((byte) Wire.INPUT).putInt(0).put((byte) 1).putInt(1).put((byte) Keys.FIRE).putFloat(0f).put((byte) 2)));
        rejects("negative view", raw(b -> b.put((byte) Wire.INPUT).putInt(0).put((byte) 1).putInt(1).put((byte) Keys.FIRE).putFloat(0f).put((byte) 1).putDouble(-1)));
        rejects("infinite view", raw(b -> b.put((byte) Wire.INPUT).putInt(0).put((byte) 1).putInt(1).put((byte) Keys.FIRE).putFloat(0f).put((byte) 1).putDouble(Double.POSITIVE_INFINITY)));
        rejects("trailing bytes", raw(b -> b.put((byte) Wire.INPUT).putInt(0).put((byte) 1).putInt(1).put((byte) 0).put((byte) 7)));
        rejects("oversized", new byte[Wire.MAX_INPUT_BYTES + 1]);
    }
}
