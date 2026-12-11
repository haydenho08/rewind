import { encodeInput, SnapshotDecoder } from "./codec";
import { NetworkSimulator } from "./netsim";
import type { ClientMsg, ServerMsg, WireCmd } from "./protocol";
import { RateCounter } from "./rate";

/** Reconnect backoff: 1 s, 2 s, 4 s, ... capped at 10 s, each randomised by ±25%. */
const RETRY_BASE_MS = 1000;
const RETRY_MAX_MS = 10_000;

/** Why the socket closed, and when the next attempt is (it always retries). */
export type CloseInfo = { code: number; reason: string; retryInMs: number };

/**
 * Wraps the WebSocket. Every message in either direction goes through the
 * NetworkSimulator, so the rest of the client experiences the simulated network.
 *
 * If the socket drops, it reconnects by itself with exponential backoff (so a restarting or
 * waking server isn't hit by every client at once). Each socket gets a generation number:
 * the simulator may still be holding delayed messages from a dead socket, and those are
 * dropped instead of being mixed into the new connection.
 */
export class Connection {
  readonly sim = new NetworkSimulator();
  readonly sentRate = new RateCounter();
  readonly recvRate = new RateCounter();
  /** Decodes binary delta snapshots; its newest tick is the ack we send with every input. New per socket. */
  snapshots = new SnapshotDecoder();
  private bytesInWindow: { t: number; n: number }[] = [];
  private bytesOutWindow: { t: number; n: number }[] = [];

  onMessage: (msg: ServerMsg) => void = () => {};
  onOpen: () => void = () => {};
  onClose: (info: CloseInfo) => void = () => {};

  private ws!: WebSocket;
  private generation = 0;
  private failures = 0;

  constructor(private readonly url: string) {
    this.open();
  }

  /** Call once the server has accepted us (welcome), so the next drop retries quickly again. */
  markHealthy(): void {
    this.failures = 0;
  }

  private open(): void {
    const gen = ++this.generation;
    const ws = new WebSocket(this.url);
    this.ws = ws;
    this.snapshots = new SnapshotDecoder(); // a new server session has no baselines in common
    ws.binaryType = "arraybuffer";
    ws.onopen = () => this.onOpen();
    ws.onclose = (e) => {
      if (gen !== this.generation) return;
      const backoff = Math.min(RETRY_MAX_MS, RETRY_BASE_MS * 2 ** this.failures);
      const retryInMs = Math.round(backoff * (0.75 + Math.random() * 0.5));
      this.failures++;
      this.onClose({ code: e.code, reason: e.reason, retryInMs });
      setTimeout(() => this.open(), retryInMs);
    };
    ws.onmessage = (e: MessageEvent<string | ArrayBuffer>) => {
      const data = e.data;
      // The simulator decides when (and whether) the game code sees this message. Decoding
      // happens on delivery, so the decoder sees snapshots lost and reordered, like the game.
      this.sim.inbound(() => {
        if (gen !== this.generation) return; // delayed message from a socket that has since died
        const now = performance.now();
        this.recvRate.hit(now);
        if (typeof data === "string") {
          this.bytesInWindow.push({ t: now, n: data.length });
          this.onMessage(JSON.parse(data) as ServerMsg);
          return;
        }
        this.bytesInWindow.push({ t: now, n: data.byteLength });
        const snap = this.snapshots.decode(data);
        if (snap) this.onMessage(snap);
      });
    };
  }

  get isOpen(): boolean {
    return this.ws.readyState === WebSocket.OPEN;
  }

  send(msg: ClientMsg): void {
    const text = JSON.stringify(msg);
    this.sentRate.hit();
    const ws = this.ws; // a delayed send must not leak onto a newer socket
    this.sim.outbound(() => {
      if (ws.readyState === WebSocket.OPEN) ws.send(text);
    });
  }

  /**
   * Sends input commands (binary). Each message also acks the newest snapshot we decoded, so
   * the server can delta-compress against it.
   */
  sendInput(cmds: readonly WireCmd[]): void {
    const buf = encodeInput(this.snapshots.newestTick, cmds);
    this.sentRate.hit();
    this.bytesOutWindow.push({ t: performance.now(), n: buf.byteLength });
    const ws = this.ws;
    this.sim.outbound(() => {
      if (ws.readyState === WebSocket.OPEN) ws.send(buf);
    });
  }

  /** Payload bytes per second sent as inputs over the last second. */
  bytesOutPerSecond(now = performance.now()): number {
    this.bytesOutWindow = this.bytesOutWindow.filter((b) => b.t >= now - 1000);
    return this.bytesOutWindow.reduce((sum, b) => sum + b.n, 0);
  }

  /** Payload bytes per second received by the game code over the last second. */
  bytesInPerSecond(now = performance.now()): number {
    this.bytesInWindow = this.bytesInWindow.filter((b) => b.t >= now - 1000);
    return this.bytesInWindow.reduce((sum, b) => sum + b.n, 0);
  }

  static defaultUrl(): string {
    const proto = location.protocol === "https:" ? "wss" : "ws";
    return `${proto}://${location.host}/ws`;
  }
}
