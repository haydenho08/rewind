import { encodeInput, SnapshotDecoder } from "./codec";
import { NetworkSimulator } from "./netsim";
import type { ClientMsg, ServerMsg, WireCmd } from "./protocol";
import { RateCounter } from "./rate";

/**
 * Wraps the WebSocket. Every message in either direction goes through the
 * NetworkSimulator, so the rest of the client experiences the simulated network.
 */
export class Connection {
  readonly sim = new NetworkSimulator();
  readonly sentRate = new RateCounter();
  readonly recvRate = new RateCounter();
  /** Decodes binary delta snapshots; its newest tick is the ack we send with every input. */
  readonly snapshots = new SnapshotDecoder();
  private bytesInWindow: { t: number; n: number }[] = [];
  private bytesOutWindow: { t: number; n: number }[] = [];

  onMessage: (msg: ServerMsg) => void = () => {};
  onOpen: () => void = () => {};
  onClose: (reason: string) => void = () => {};

  private ws: WebSocket;

  constructor(url: string) {
    this.ws = new WebSocket(url);
    this.ws.binaryType = "arraybuffer";
    this.ws.onopen = () => this.onOpen();
    this.ws.onclose = (e) => this.onClose(e.reason || `code ${e.code}`);
    this.ws.onmessage = (e: MessageEvent<string | ArrayBuffer>) => {
      const data = e.data;
      // The simulator decides when (and whether) the game code sees this message. Decoding
      // happens on delivery, so the decoder sees snapshots lost and reordered, like the game.
      this.sim.inbound(() => {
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
    this.sim.outbound(() => {
      if (this.ws.readyState === WebSocket.OPEN) this.ws.send(text);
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
    this.sim.outbound(() => {
      if (this.ws.readyState === WebSocket.OPEN) this.ws.send(buf);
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
