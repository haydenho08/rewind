import { NetworkSimulator } from "./netsim";
import type { ClientMsg, ServerMsg } from "./protocol";
import { RateCounter } from "./rate";

/**
 * Wraps the WebSocket. Every message in either direction goes through the
 * NetworkSimulator, so the rest of the client experiences the simulated network.
 */
export class Connection {
  readonly sim = new NetworkSimulator();
  readonly sentRate = new RateCounter();
  readonly recvRate = new RateCounter();
  private bytesInWindow: { t: number; n: number }[] = [];

  onMessage: (msg: ServerMsg) => void = () => {};
  onOpen: () => void = () => {};
  onClose: (reason: string) => void = () => {};

  private ws: WebSocket;

  constructor(url: string) {
    this.ws = new WebSocket(url);
    this.ws.onopen = () => this.onOpen();
    this.ws.onclose = (e) => this.onClose(e.reason || `code ${e.code}`);
    this.ws.onmessage = (e: MessageEvent<string>) => {
      const text = e.data;
      // The simulator decides when (and whether) the game code sees this message.
      this.sim.inbound(() => {
        const now = performance.now();
        this.recvRate.hit(now);
        this.bytesInWindow.push({ t: now, n: text.length });
        this.onMessage(JSON.parse(text) as ServerMsg);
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

  /** Bytes per second received by the game code over the last second (JSON text length). */
  bytesInPerSecond(now = performance.now()): number {
    this.bytesInWindow = this.bytesInWindow.filter((b) => b.t >= now - 1000);
    return this.bytesInWindow.reduce((sum, b) => sum + b.n, 0);
  }

  static defaultUrl(): string {
    const proto = location.protocol === "https:" ? "wss" : "ws";
    return `${proto}://${location.host}/ws`;
  }
}
