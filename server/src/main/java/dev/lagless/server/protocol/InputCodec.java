package dev.lagless.server.protocol;

import dev.lagless.sim.InputCmd;
import dev.lagless.sim.Keys;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Binary input message (client to server, 30/s):
 * <pre>
 *   type u8 (=2) | ackTick u32 (newest snapshot decoded, 0 = none) | count u8 (1-4)
 *   per command: seq u32 | keys u8 | if FIRE: aim f32 | hasView u8 | [view f64]
 * </pre>
 * Commands are oldest first; all but the last repeat earlier commands (input redundancy).
 *
 * <p>{@code aim} is a 32-bit float: the client rounds its angle to float32 BEFORE using it, so
 * its predicted tracer and the server's shot use the identical angle. {@code view} stays a
 * 64-bit double, because lag compensation should rebuild exactly what the client drew.
 *
 * <p>"Never trust the client": the decoder checks every length, range and ordering, and that
 * there are no trailing bytes.
 */
public final class InputCodec {
    private InputCodec() {}

    public static byte[] encode(long ackTick, List<InputCmd> cmds) {
        ByteBuffer b = ByteBuffer.allocate(Wire.MAX_INPUT_BYTES);
        b.put((byte) Wire.INPUT).putInt((int) ackTick).put((byte) cmds.size());
        for (InputCmd c : cmds) {
            b.putInt(c.seq()).put((byte) c.keys());
            if (c.fires()) {
                b.putFloat((float) c.aim());
                b.put((byte) (c.hasViewTick() ? 1 : 0));
                if (c.hasViewTick()) b.putDouble(c.viewTick());
            }
        }
        byte[] out = new byte[b.position()];
        b.flip().get(out);
        return out;
    }

    public static ClientMessage.Input decode(byte[] data) throws ProtocolException {
        if (data.length > Wire.MAX_INPUT_BYTES) throw new ProtocolException("input too large");
        try {
            ByteBuffer b = ByteBuffer.wrap(data);
            if (b.get() != Wire.INPUT) throw new ProtocolException("unknown binary message type");
            long ackTick = Integer.toUnsignedLong(b.getInt());
            int count = Byte.toUnsignedInt(b.get());
            if (count < 1 || count > ClientMessageParser.MAX_CMDS_PER_INPUT) {
                throw new ProtocolException("input must hold 1-" + ClientMessageParser.MAX_CMDS_PER_INPUT + " commands");
            }
            List<InputCmd> cmds = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                int seq = b.getInt();
                int keys = Byte.toUnsignedInt(b.get());
                if (seq < 1) throw new ProtocolException("seq must be >= 1");
                if (!Keys.isValid(keys)) throw new ProtocolException("invalid keys bitmask");
                if (!cmds.isEmpty() && seq <= cmds.get(cmds.size() - 1).seq()) {
                    throw new ProtocolException("command seqs must strictly increase");
                }
                if (!Keys.has(keys, Keys.FIRE)) {
                    cmds.add(new InputCmd(seq, keys));
                    continue;
                }
                double aim = b.getFloat();
                if (!(Math.abs(aim) <= InputCmd.MAX_AIM)) throw new ProtocolException("aim out of range");
                int hasView = Byte.toUnsignedInt(b.get());
                if (hasView > 1) throw new ProtocolException("bad view flag");
                double view = Double.NaN;
                if (hasView == 1) {
                    view = b.getDouble();
                    if (!(view >= 0) || !Double.isFinite(view)) throw new ProtocolException("view must be a finite number >= 0");
                }
                cmds.add(new InputCmd(seq, keys, aim, view));
            }
            if (b.hasRemaining()) throw new ProtocolException("trailing bytes");
            return new ClientMessage.Input(cmds, ackTick);
        } catch (BufferUnderflowException e) {
            throw new ProtocolException("truncated input");
        }
    }
}
