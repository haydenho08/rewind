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
 * Jitter makes each sample noisy, so we use the MINIMUM offset seen over the last second:
 * the fastest packet is the one least delayed by jitter. That's the trick NTP-style clock
 * sync uses too.
 *   - A single late packet can't move a minimum, so it doesn't drag the timeline later.
 *     It just arrives "late", and the interpolation delay is the margin that absorbs that.
 *   - A lasting latency increase raises every sample in the window, so the estimate follows
 *     within about 1 s. (A first version that only crept upwards slowly took ~3 s, and
 *     extrapolated 53% of frames in the first second after the network got worse.)
 * The estimate then glides toward that target instead of jumping, so render time never
 * leaps forward or backward visibly.
 *
 * Pure: arrival times are passed in.
 */
export class ServerClock {
  /** Sliding window of recent offset samples (about 1 s of snapshots). */
  static readonly WINDOW = 30;
  /** Fraction of the way the estimate moves toward the target per snapshot: 0.8^10 ≈ 0.1, so ~90% settled in 10 snapshots (0.33 s). */
  static readonly GLIDE = 0.2;

  private window: number[] = [];
  private offset: number | null = null;

  observe(tick: number, arrivalMs: number): void {
    const sample = arrivalMs - tick * TICK_MS;
    this.window.push(sample);
    if (this.window.length > ServerClock.WINDOW) this.window.shift();
    const target = Math.min(...this.window);
    this.offset = this.offset === null ? target : this.offset + (target - this.offset) * ServerClock.GLIDE;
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
