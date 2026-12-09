import { describe, expect, it } from "vitest";
import { Predictor, type InputCmd } from "./prediction";
import { ARENA_WIDTH, DT, Keys, PLAYER_RADIUS, PLAYER_SPEED } from "./sim/config";
import { step, type Vec } from "./sim/movement";

const STEP = PLAYER_SPEED * DT;

/**
 * A tiny authoritative server + network, driven one tick at a time.
 * Inputs reach the server `upTicks` after being sent; snapshots reach the client `downTicks`
 * after being produced. `dropInput(seq)` decides whether an input is lost on the way.
 */
class Harness {
  server: Vec = { x: 600, y: 400 };
  serverAck = 0;
  tick = 0;
  private seq = 0;
  private toServer: { at: number; cmd: InputCmd }[] = [];
  private toClient: { at: number; pos: Vec; ack: number }[] = [];

  constructor(
    readonly predictor: Predictor,
    private upTicks: number,
    private downTicks: number,
    private dropInput: (seq: number) => boolean = () => false,
  ) {}

  /**
   * One tick: client samples+predicts+sends, server processes, client receives snapshots.
   * keys = null means the client sends nothing this tick (used to drain the network).
   */
  run(keys: number | null): void {
    this.tick++;
    if (keys !== null) {
      const cmd = { seq: ++this.seq, keys };
      this.predictor.applyLocalInput(cmd);
      if (!this.dropInput(cmd.seq)) this.toServer.push({ at: this.tick + this.upTicks, cmd });
    }

    // Server: apply inputs that have arrived (same rule as World.applyInput).
    for (const m of this.toServer.filter((m) => m.at <= this.tick)) {
      if (m.cmd.seq > this.serverAck) {
        this.server = step(this.server.x, this.server.y, m.cmd.keys, DT);
        this.serverAck = m.cmd.seq;
      }
    }
    this.toServer = this.toServer.filter((m) => m.at > this.tick);
    this.toClient.push({ at: this.tick + this.downTicks, pos: { ...this.server }, ack: this.serverAck });

    // Client: receive snapshots that have arrived.
    for (const s of this.toClient.filter((s) => s.at <= this.tick)) this.predictor.onServerState(s.pos, s.ack);
    this.toClient = this.toClient.filter((s) => s.at > this.tick);
  }

  /** Stop sending and let every message in flight arrive. */
  settle(): void {
    for (let i = 0; i < this.upTicks + this.downTicks + 2; i++) this.run(null);
  }
}

const both = () => new Predictor({ prediction: true, reconciliation: true });
const path = (n: number) => Array.from({ length: n }, (_, i) => [Keys.RIGHT, Keys.RIGHT | Keys.DOWN, Keys.UP, 0, Keys.LEFT][i % 5]!);

describe("client-side prediction", () => {
  it("moves the local player on the same tick the key is pressed", () => {
    const h = new Harness(both(), 3, 3);
    h.run(0);
    h.settle(); // first server state received
    const before = h.predictor.position!;
    h.run(Keys.RIGHT);
    expect(h.predictor.position!.x).toBe(before.x + STEP); // no round trip needed
    expect(h.server.x).toBe(before.x); // the server hasn't even seen it yet
  });

  it("has no position until the first server state, then replays inputs sent meanwhile", () => {
    const p = both();
    p.applyLocalInput({ seq: 1, keys: Keys.RIGHT });
    p.applyLocalInput({ seq: 2, keys: Keys.RIGHT });
    expect(p.position).toBeNull();
    p.onServerState({ x: 100, y: 100 }, 0); // server hasn't processed either yet
    expect(p.position).toEqual({ x: 100 + STEP + STEP, y: 100 });
  });

  it("with prediction off, simply shows the server position (Stage 1 behaviour)", () => {
    const p = new Predictor({ prediction: false, reconciliation: true });
    p.onServerState({ x: 10, y: 20 }, 0);
    p.applyLocalInput({ seq: 1, keys: Keys.RIGHT });
    expect(p.position).toEqual({ x: 10, y: 20 });
  });
});

describe("server reconciliation", () => {
  it("never corrects when client and server process the same inputs (150 ms RTT)", () => {
    // 150 ms RTT at 30 Hz is about 4.5 ticks: split 2 up + 3 down.
    const h = new Harness(both(), 2, 3);
    path(300).forEach((k) => h.run(k));
    h.settle();
    expect(h.predictor.corrections).toBe(0);
    expect(h.predictor.position).toEqual(h.server); // exact, not approximately
    expect(h.predictor.pendingCount).toBe(0);
  });

  it("keeps exactly the unacknowledged inputs pending", () => {
    const h = new Harness(both(), 2, 3);
    for (let i = 0; i < 20; i++) h.run(Keys.RIGHT);
    // Inputs sent in the last up+down ticks can't have been acked in a received snapshot.
    expect(h.predictor.pendingCount).toBe(2 + 3);
  });

  it("corrects to the server when an input is lost, then agrees exactly again", () => {
    const h = new Harness(both(), 2, 3, (seq) => seq === 10);
    for (let i = 0; i < 40; i++) h.run(Keys.RIGHT);
    h.settle();
    // The server never applied input 10, so it is one step behind what we predicted.
    expect(h.predictor.corrections).toBe(1);
    expect(h.predictor.lastCorrection).toBeCloseTo(STEP, 9);
    expect(h.predictor.position).toEqual(h.server);
  });

  it("survives heavy random loss and still converges to the server exactly", () => {
    let seed = 42;
    const rand = () => ((seed = (seed * 1103515245 + 12345) % 2 ** 31) / 2 ** 31);
    const h = new Harness(both(), 4, 5, () => rand() < 0.2);
    path(500).forEach((k) => h.run(k));
    h.settle();
    expect(h.predictor.corrections).toBeGreaterThan(0);
    expect(h.predictor.position).toEqual(h.server);
  });

  it("agrees with the server while pushing against a wall (clamping is deterministic too)", () => {
    const h = new Harness(both(), 2, 3);
    for (let i = 0; i < 200; i++) h.run(Keys.RIGHT); // runs into the right wall and stays there
    h.settle();
    expect(h.server.x).toBe(ARENA_WIDTH - PLAYER_RADIUS);
    expect(h.predictor.corrections).toBe(0);
  });

  it("ignores a stale (out-of-order) server state", () => {
    const p = both();
    p.onServerState({ x: 100, y: 100 }, 0);
    for (let s = 1; s <= 3; s++) p.applyLocalInput({ seq: s, keys: Keys.RIGHT });
    p.onServerState({ x: 100 + 2 * STEP, y: 100 }, 2); // newer: acks 1-2
    const pos = p.position;
    p.onServerState({ x: 100 + STEP, y: 100 }, 1); // older snapshot arrives late
    expect(p.position).toEqual(pos);
    expect(p.corrections).toBe(0);
  });

  it("without reconciliation, snaps back when you start moving and then lags a full RTT behind", () => {
    const noRecon = new Harness(new Predictor({ prediction: true, reconciliation: false }), 2, 3);
    const recon = new Harness(both(), 2, 3);
    for (const h of [noRecon, recon]) {
      h.run(0);
      h.settle();
    }
    const startX = recon.predictor.position!.x;
    for (let i = 0; i < 30; i++) {
      noRecon.run(Keys.RIGHT);
      recon.run(Keys.RIGHT);
    }
    // The first snapshot after we start moving doesn't include our input yet: we jump back.
    expect(noRecon.predictor.corrections).toBeGreaterThan(0);
    // With reconciliation we are exactly where our 30 inputs put us...
    expect(recon.predictor.position!.x).toBeCloseTo(startX + 30 * STEP, 9);
    // ...without it we show the server's old position: the 5 in-flight inputs are "lost"
    // from the display, exactly the delay prediction was supposed to hide.
    expect(noRecon.predictor.position!.x).toBeCloseTo(startX + 25 * STEP, 9);
  });

  it("caps the pending buffer if the server stops acknowledging", () => {
    const p = both();
    for (let s = 1; s <= Predictor.MAX_PENDING + 50; s++) p.applyLocalInput({ seq: s, keys: 0 });
    expect(p.pendingCount).toBe(Predictor.MAX_PENDING);
  });
});

describe("death and respawn (Stage 4)", () => {
  it("stays where it fell while down, and respawn snaps without counting as a misprediction", () => {
    const p = both();
    p.onServerState({ x: 100, y: 100 }, 0);
    p.applyLocalInput({ seq: 1, keys: Keys.RIGHT });
    // The server applied seq 1, then we were eliminated at x = 100 + STEP.
    p.onServerState({ x: 100 + STEP, y: 100 }, 1, false);
    p.applyLocalInput({ seq: 2, keys: Keys.RIGHT }); // the server will ignore this movement
    expect(p.position).toEqual({ x: 100 + STEP, y: 100 });

    // Respawn far away. seq 2 was applied while down; seq 3 is still pending and will be
    // applied after the respawn, so it is replayed from the spawn point.
    p.applyLocalInput({ seq: 3, keys: Keys.DOWN });
    p.onServerState({ x: 900, y: 600 }, 2, true);
    expect(p.position).toEqual({ x: 900, y: 600 + STEP });
    expect(p.corrections).toBe(0);
  });
});
