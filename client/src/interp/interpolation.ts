/**
 * Entity interpolation for REMOTE players (Gambetta part 3, Valve's "entity interpolation").
 *
 * The server sends snapshots 30 times a second, but the screen draws 60+ times a second,
 * and jitter makes snapshots arrive unevenly. Drawing the latest snapshot as-is looks choppy
 * and freezes whenever a snapshot is late. Instead we draw other players slightly IN THE
 * PAST (render time = now - interpolation delay), where we already hold snapshots on both
 * sides, and blend between them.
 *
 *  snapshots:   t=10      t=11      t=12  (t=13 late)  t=14
 *                 |---------|---------|------------------|
 *                                ^ render time (e.g. 3 ticks behind the newest)
 *                                  lerp between t=11 and t=12
 *
 * Handling the awkward cases:
 * - Missing snapshot (lost): we just interpolate across the gap (from 12 to 14).
 * - Late / out-of-order snapshot: inserted in tick order; still useful if it is ahead of
 *   render time.
 * - Buffer runs dry (render time passes the newest snapshot): extrapolate along the last
 *   known velocity for a short while (dead reckoning), then hold still. Extrapolation guesses,
 *   so it is capped.
 * - Player joins: hidden until render time reaches their first snapshot.
 * - Player leaves: removed once render time passes their last snapshot.
 *
 * Pure: no DOM, no clocks; the caller passes the render tick.
 */

/** hp is a step value, not blended: it takes the value of the snapshot at or before render time. */
export type EntityState = { id: number; name: string; x: number; y: number; hp: number };
type Sample = { tick: number; x: number; y: number; hp: number };

export type SampleMode = "interpolated" | "extrapolated" | "held";
export type RenderedEntity = EntityState & { mode: SampleMode };

export type InterpolationStats = { interpolated: number; extrapolated: number; held: number; lateInserted: number };

class EntityTrack {
  samples: Sample[] = [];
  constructor(
    readonly id: number,
    public name: string,
  ) {}

  /** Insert keeping tick order; returns false for a duplicate. */
  insert(s: Sample): "appended" | "inserted" | "duplicate" {
    const arr = this.samples;
    if (arr.length === 0 || s.tick > arr[arr.length - 1]!.tick) {
      arr.push(s);
      return "appended";
    }
    let i = arr.length - 1;
    while (i >= 0 && arr[i]!.tick > s.tick) i--;
    if (i >= 0 && arr[i]!.tick === s.tick) return "duplicate";
    arr.splice(i + 1, 0, s);
    return "inserted";
  }

  get first(): Sample {
    return this.samples[0]!;
  }
  get last(): Sample {
    return this.samples[this.samples.length - 1]!;
  }
}

export class EntityInterpolator {
  private tracks = new Map<number, EntityTrack>();
  private newestTick = -Infinity;

  /** Max ticks to extrapolate past the newest snapshot before holding still (3 ticks = 100 ms). */
  maxExtrapolationTicks = 3;
  extrapolation = true;

  stats: InterpolationStats = { interpolated: 0, extrapolated: 0, held: 0, lateInserted: 0 };

  /** Feed every snapshot, including late or out-of-order ones. */
  push(tick: number, entities: readonly EntityState[]): void {
    const isLate = tick < this.newestTick;
    this.newestTick = Math.max(this.newestTick, tick);
    for (const e of entities) {
      let t = this.tracks.get(e.id);
      if (!t) {
        t = new EntityTrack(e.id, e.name);
        this.tracks.set(e.id, t);
      }
      const r = t.insert({ tick, x: e.x, y: e.y, hp: e.hp });
      if (r === "inserted" && isLate) this.stats.lateInserted++;
    }
  }

  /** Positions to draw at fractional server tick `renderTick`. */
  sample(renderTick: number): RenderedEntity[] {
    const out: RenderedEntity[] = [];
    for (const [id, t] of this.tracks) {
      // A track whose newest sample is older than the newest snapshot was absent from that
      // snapshot: the player left. Remove it once render time has caught up with its last sample.
      const left = t.last.tick < this.newestTick;
      if (left && renderTick >= t.last.tick) {
        this.tracks.delete(id);
        continue;
      }
      if (renderTick < t.first.tick) continue; // joined "in the future" relative to render time

      this.prune(t, renderTick);
      const pos = this.position(t, renderTick, left);
      this.stats[pos.mode]++;
      out.push({ id, name: t.name, ...pos });
    }
    return out;
  }

  private position(t: EntityTrack, renderTick: number, left: boolean): { x: number; y: number; hp: number; mode: SampleMode } {
    const s = t.samples;
    // Find the pair (a, b) with a.tick <= renderTick < b.tick.
    for (let i = 0; i < s.length - 1; i++) {
      const a = s[i]!;
      const b = s[i + 1]!;
      if (renderTick >= a.tick && renderTick < b.tick) {
        const f = (renderTick - a.tick) / (b.tick - a.tick); // works across gaps from lost snapshots
        return { x: a.x + (b.x - a.x) * f, y: a.y + (b.y - a.y) * f, hp: a.hp, mode: "interpolated" };
      }
    }

    // Render time is at/after the newest sample: the buffer ran dry.
    const last = t.last;
    const prev = s.length >= 2 ? s[s.length - 2]! : null;
    const ahead = renderTick - last.tick;
    // Never extrapolate across a death or respawn: the "velocity" would be a teleport.
    if (this.extrapolation && !left && prev && ahead > 0 && prev.hp > 0 && last.hp > 0) {
      // Dead reckoning: continue at the last known velocity, but only for a short time.
      const k = Math.min(ahead, this.maxExtrapolationTicks) / (last.tick - prev.tick);
      const mode = ahead <= this.maxExtrapolationTicks ? "extrapolated" : "held";
      return { x: last.x + (last.x - prev.x) * k, y: last.y + (last.y - prev.y) * k, hp: last.hp, mode };
    }
    return { x: last.x, y: last.y, hp: last.hp, mode: ahead > 0 ? "held" : "interpolated" };
  }

  /** Drop samples we can never need again: keep one at or before render time. */
  private prune(t: EntityTrack, renderTick: number): void {
    const s = t.samples;
    let keepFrom = 0;
    for (let i = 0; i < s.length; i++) if (s[i]!.tick <= renderTick) keepFrom = i;
    // Keep one more before that so extrapolation still has a velocity.
    keepFrom = Math.max(0, keepFrom - 1);
    if (keepFrom > 0) s.splice(0, keepFrom);
  }

  /** How many snapshots are buffered ahead of render time (for the overlay). */
  bufferedAhead(renderTick: number): number {
    let max = 0;
    for (const t of this.tracks.values()) max = Math.max(max, t.samples.filter((s) => s.tick > renderTick).length);
    return max;
  }

  get newest(): number {
    return this.newestTick;
  }

  get trackCount(): number {
    return this.tracks.size;
  }
}
