import { TICK_RATE } from "../sim/config";

export const TICK_MS = 1000 / TICK_RATE;

/**
 * Maps the server's timeline (tick numbers) onto the client's clock.
 *
 * Interpolation needs to know "which server tick is it right now, from my point of view?"
 * We can't ask the server (the answer would be a round trip stale), so we estimate it from
 * snapshot arrivals: snapshot `tick` was produced at server time tick * TICK_MS and arrived
 * at local time `arrivalMs`. The difference, `offset`, is the clock difference plus the
 * one-way network delay.
 *
 * Jitter makes each sample noisy. We track the LOWER ENVELOPE (the fastest arrivals) with
 * an asymmetric filter:
 *   - a sample below the estimate (an unusually fast packet) pulls it down quickly,
 *   - a sample above it (a late packet) nudges it up very slowly.
 * Late packets therefore don't drag the whole timeline later. They just arrive "late", and
 * the interpolation delay is the margin that absorbs that lateness. The slow upward creep
 * lets the estimate follow a real, lasting increase in latency.
 *
 * Pure: arrival times are passed in.
 */
export class ServerClock {
  private offset: number | null = null;

  static readonly FAST = 0.5;
  static readonly SLOW = 0.005;

  observe(tick: number, arrivalMs: number): void {
    const sample = arrivalMs - tick * TICK_MS;
    if (this.offset === null) {
      this.offset = sample;
    } else {
      const alpha = sample < this.offset ? ServerClock.FAST : ServerClock.SLOW;
      this.offset += (sample - this.offset) * alpha;
    }
  }

  get ready(): boolean {
    return this.offset !== null;
  }

  /** Estimated server tick (fractional) at local time `nowMs`. */
  tickAt(nowMs: number): number {
    if (this.offset === null) throw new Error("no snapshots observed yet");
    return (nowMs - this.offset) / TICK_MS;
  }
}
