// Explicit .ts extensions so Node can run this file directly too (scripts/bot.ts).
import type { PlayerSnap, ShotSnap, SnapshotMsg, WireCmd } from "./protocol.ts";
import { FIRE, POSITION_SCALE } from "../sim/config.ts";

/**
 * Binary wire format, TypeScript side. Mirrors server/.../protocol/SnapshotCodec.java and
 * InputCodec.java; codec.test.ts checks both against shared/test-vectors/protocol.json.
 * Big-endian throughout (DataView's default, and Java's).
 */
const SNAPSHOT = 1;
const INPUT = 2;
const F_POS = 1;
const F_HP = 2;
const F_SCORE = 4;
const F_NAME = 8;
const S_REWOUND = 1;
const S_HIT = 2;
const S_KILL = 4;
const TRACER_SCALE = 8;
const REWIND_SCALE = 10;
/** Must match SnapshotHistory.CAPACITY on the server. */
export const HISTORY_TICKS = 64;

/**
 * Input message: type u8 | ackTick u32 | count u8 | per command: seq u32 | keys u8 |
 * if FIRE: aim f32 | hasView u8 | [view f64]. `aim` must already be float32-rounded
 * (Math.fround), so the client's predicted tracer uses exactly the angle the server will.
 */
export function encodeInput(ackTick: number, cmds: readonly WireCmd[]): ArrayBuffer {
  let size = 6;
  for (const c of cmds) size += 5 + (c.keys & FIRE ? 5 + (c.view !== undefined ? 8 : 0) : 0);
  const buf = new ArrayBuffer(size);
  const v = new DataView(buf);
  let o = 0;
  v.setUint8(o, INPUT);
  v.setUint32(o + 1, ackTick);
  v.setUint8(o + 5, cmds.length);
  o += 6;
  for (const c of cmds) {
    v.setUint32(o, c.seq);
    v.setUint8(o + 4, c.keys);
    o += 5;
    if (c.keys & FIRE) {
      v.setFloat32(o, c.aim ?? 0);
      v.setUint8(o + 4, c.view !== undefined ? 1 : 0);
      o += 5;
      if (c.view !== undefined) {
        v.setFloat64(o, c.view);
        o += 8;
      }
    }
  }
  return buf;
}

type State = Map<number, PlayerSnap>;

/**
 * Decodes delta snapshots. Keeps the states it decoded (by tick) so later deltas can be applied
 * to whichever baseline the server chose: the newest tick WE acked when it encoded them. A
 * delta whose baseline we don't have (it was lost, or is too old) can't be decoded; it is
 * dropped and not acked, and the server keeps sending against our last ack (or a full snapshot)
 * until we catch up.
 */
export class SnapshotDecoder {
  private history = new Map<number, State>();
  /** Newest tick decoded: what we ack in our inputs. 0 = nothing yet. */
  newestTick = 0;
  undecodable = 0;

  decode(buf: ArrayBuffer): SnapshotMsg | null {
    const v = new DataView(buf);
    if (v.getUint8(0) !== SNAPSHOT) throw new Error("not a snapshot");
    const tick = v.getUint32(1);
    const baseline = v.getUint32(5);
    const ack = v.getUint32(9);
    const base = baseline === 0 ? new Map<number, PlayerSnap>() : this.history.get(baseline);
    if (!base) {
      this.undecodable++;
      return null;
    }
    const state: State = new Map(base);
    let o = 13;
    const changed = v.getUint16(o);
    o += 2;
    for (let i = 0; i < changed; i++) {
      const id = v.getUint16(o);
      const mask = v.getUint8(o + 2);
      o += 3;
      const p: PlayerSnap = { ...(state.get(id) ?? { id, name: "", x: 0, y: 0, hp: 0, k: 0, d: 0 }) };
      if (mask & F_POS) {
        p.x = v.getUint16(o) / POSITION_SCALE;
        p.y = v.getUint16(o + 2) / POSITION_SCALE;
        o += 4;
      }
      if (mask & F_HP) p.hp = v.getUint8(o++);
      if (mask & F_SCORE) {
        p.k = v.getUint16(o);
        p.d = v.getUint16(o + 2);
        o += 4;
      }
      if (mask & F_NAME) {
        const len = v.getUint8(o++);
        p.name = new TextDecoder().decode(new Uint8Array(buf, o, len));
        o += len;
      }
      state.set(id, p);
    }
    const removed = v.getUint16(o);
    o += 2;
    for (let i = 0; i < removed; i++, o += 2) state.delete(v.getUint16(o));

    const shotCount = v.getUint16(o);
    o += 2;
    const shots: ShotSnap[] = [];
    for (let i = 0; i < shotCount; i++) {
      const s: ShotSnap = {
        by: v.getUint16(o),
        seq: v.getInt32(o + 2),
        x1: v.getInt16(o + 6) / TRACER_SCALE,
        y1: v.getInt16(o + 8) / TRACER_SCALE,
        x2: v.getInt16(o + 10) / TRACER_SCALE,
        y2: v.getInt16(o + 12) / TRACER_SCALE,
      };
      const flags = v.getUint8(o + 14);
      o += 15;
      if (flags & S_REWOUND) {
        s.rw = v.getUint16(o) / REWIND_SCALE;
        o += 2;
      }
      if (flags & S_HIT) {
        s.hit = v.getUint16(o);
        s.kill = (flags & S_KILL) !== 0;
        s.hx = v.getFloat64(o + 2);
        s.hy = v.getFloat64(o + 10);
        s.nx = v.getUint16(o + 18) / POSITION_SCALE;
        s.ny = v.getUint16(o + 20) / POSITION_SCALE;
        o += 22;
      }
      shots.push(s);
    }
    if (o !== buf.byteLength) throw new Error("trailing bytes in snapshot");

    this.history.set(tick, state);
    this.newestTick = Math.max(this.newestTick, tick);
    for (const t of this.history.keys()) if (t <= this.newestTick - HISTORY_TICKS) this.history.delete(t);
    const players = [...state.values()].sort((a, b) => a.id - b.id);
    return { t: "snapshot", tick, baseline, ack, players, shots, bytes: buf.byteLength };
  }
}
