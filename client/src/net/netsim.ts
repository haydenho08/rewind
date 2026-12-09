/**
 * Network condition simulator: sits between the game code and the real WebSocket and
 * delays or drops each message, in both directions, to imitate a bad connection.
 *
 * - latency: added ROUND-TRIP time; half is applied on the way out, half on the way in.
 * - jitter:  each message gets an extra random delay in [-jitter, +jitter] (one way).
 *            Because each message is delayed independently, messages can arrive out of
 *            order, as they would over UDP.
 * - loss:    each message is dropped with this probability (one way).
 *
 * Important caveat (good interview point): a real WebSocket runs over TCP, which never
 * loses or reorders messages; TCP turns packet loss into extra latency (retransmits plus
 * head-of-line blocking). Simulating UDP-style loss here is deliberate: it is the harsher
 * case, and it forces the code to cope with missing and out-of-order messages, which it
 * will need for real if the transport ever moves to WebRTC/WebTransport datagrams.
 */
export type NetConditions = { latencyMs: number; jitterMs: number; lossPct: number };

export const PRESETS: Record<string, NetConditions> = {
  Off: { latencyMs: 0, jitterMs: 0, lossPct: 0 },
  "LAN (20 ms)": { latencyMs: 20, jitterMs: 2, lossPct: 0 },
  "Typical (150 ms)": { latencyMs: 150, jitterMs: 10, lossPct: 1 },
  "Bad Wi-Fi": { latencyMs: 250, jitterMs: 60, lossPct: 5 },
};

const STORAGE_KEY = "lagless.netsim";

export class NetworkSimulator {
  conditions: NetConditions;
  droppedOut = 0;
  droppedIn = 0;

  constructor() {
    this.conditions = load() ?? { ...PRESETS.Off! };
  }

  set(c: NetConditions): void {
    this.conditions = { ...c };
    localStorage.setItem(STORAGE_KEY, JSON.stringify(this.conditions));
  }

  /** Runs `deliver` after the simulated one-way delay, or never if the message is "lost". */
  outbound(deliver: () => void): void {
    if (this.shouldDrop()) {
      this.droppedOut++;
      return;
    }
    this.delay(deliver);
  }

  inbound(deliver: () => void): void {
    if (this.shouldDrop()) {
      this.droppedIn++;
      return;
    }
    this.delay(deliver);
  }

  private shouldDrop(): boolean {
    return Math.random() * 100 < this.conditions.lossPct;
  }

  private delay(deliver: () => void): void {
    const { latencyMs, jitterMs } = this.conditions;
    const ms = Math.max(0, latencyMs / 2 + (Math.random() * 2 - 1) * jitterMs);
    if (ms === 0) deliver();
    else setTimeout(deliver, ms);
  }
}

function load(): NetConditions | null {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) return null;
    const c = JSON.parse(raw) as Partial<NetConditions>;
    if (typeof c.latencyMs !== "number" || typeof c.jitterMs !== "number" || typeof c.lossPct !== "number") {
      return null;
    }
    return { latencyMs: c.latencyMs, jitterMs: c.jitterMs, lossPct: c.lossPct };
  } catch {
    return null;
  }
}
