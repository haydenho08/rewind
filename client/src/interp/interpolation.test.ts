import { describe, expect, it } from "vitest";
import { ServerClock, TICK_MS } from "./clock";
import { EntityInterpolator, type EntityState } from "./interpolation";

const bob = (x: number, y = 0): EntityState => ({ id: 2, name: "bob", x, y, hp: 100 });

describe("EntityInterpolator", () => {
  it("blends linearly between the two snapshots around render time", () => {
    const ip = new EntityInterpolator();
    ip.push(10, [bob(100)]);
    ip.push(11, [bob(110)]);
    const [e] = ip.sample(10.25);
    expect(e!.x).toBeCloseTo(102.5, 9);
    expect(e!.mode).toBe("interpolated");
  });

  it("interpolates straight across a missing (lost) snapshot", () => {
    const ip = new EntityInterpolator();
    ip.push(10, [bob(100)]);
    ip.push(12, [bob(120)]); // tick 11 never arrived
    expect(ip.sample(11)[0]!.x).toBeCloseTo(110, 9);
  });

  it("puts a late, out-of-order snapshot in its place and uses it", () => {
    const ip = new EntityInterpolator();
    ip.push(10, [bob(100)]);
    ip.push(12, [bob(120)]);
    ip.push(11, [bob(130)]); // arrives late; the real path went via 130
    expect(ip.stats.lateInserted).toBe(1);
    expect(ip.sample(11)[0]!.x).toBeCloseTo(130, 9);
  });

  it("ignores duplicate snapshots", () => {
    const ip = new EntityInterpolator();
    ip.push(10, [bob(100)]);
    ip.push(10, [bob(999)]);
    ip.push(11, [bob(110)]);
    expect(ip.sample(10)[0]!.x).toBe(100);
  });

  it("extrapolates briefly when the buffer runs dry, then holds", () => {
    const ip = new EntityInterpolator();
    ip.maxExtrapolationTicks = 3;
    ip.push(10, [bob(100)]);
    ip.push(11, [bob(110)]); // moving +10 per tick
    const e1 = ip.sample(12)[0]!;
    expect(e1.mode).toBe("extrapolated");
    expect(e1.x).toBeCloseTo(120, 9);
    const e2 = ip.sample(20)[0]!; // far past the newest snapshot
    expect(e2.mode).toBe("held");
    expect(e2.x).toBeCloseTo(140, 9); // stopped after 3 ticks of guessing
  });

  it("with extrapolation off, holds at the last snapshot", () => {
    const ip = new EntityInterpolator();
    ip.extrapolation = false;
    ip.push(10, [bob(100)]);
    ip.push(11, [bob(110)]);
    const e = ip.sample(12.5)[0]!;
    expect(e.mode).toBe("held");
    expect(e.x).toBe(110);
  });

  it("does not show a player before render time reaches their first snapshot", () => {
    const ip = new EntityInterpolator();
    ip.push(20, [bob(100)]);
    ip.push(21, [bob(110)]);
    expect(ip.sample(19)).toEqual([]);
    expect(ip.sample(20)).toHaveLength(1);
  });

  it("removes a player who left once render time passes their last snapshot", () => {
    const ip = new EntityInterpolator();
    const amy: EntityState = { id: 3, name: "amy", x: 0, y: 0, hp: 100 };
    ip.push(10, [bob(100), amy]);
    ip.push(11, [bob(110), amy]);
    ip.push(12, [amy]); // bob is gone from tick 12 on
    ip.push(13, [amy]);
    // Render time 10.5: bob is still visible (he was there in the past)...
    expect(ip.sample(10.5).map((e) => e.id).sort()).toEqual([2, 3]);
    // ...and he is not extrapolated off into the distance after leaving.
    expect(ip.sample(11.5).map((e) => e.id)).toEqual([3]);
    expect(ip.trackCount).toBe(1);
  });

  it("forgets old samples so memory stays bounded", () => {
    const ip = new EntityInterpolator();
    for (let t = 0; t < 10_000; t++) {
      ip.push(t, [bob(t)]);
      ip.sample(t - 3);
    }
    expect(ip.bufferedAhead(9_996)).toBeLessThanOrEqual(4);
  });
});

describe("ServerClock", () => {
  it("maps ticks to local time using the fastest arrivals", () => {
    const c = new ServerClock();
    // Snapshot of tick t arrives at 1000 + t*TICK_MS + 50 (one-way delay) + jitter in [0, 30).
    const jitter = [0, 25, 10, 29, 3, 18, 7, 0, 22, 14];
    for (let t = 0; t < 300; t++) c.observe(t, 1000 + t * TICK_MS + 50 + jitter[t % 10]!);
    // At local time 1000 + 300*TICK_MS + 50 the newest tick produced "now" is about 300.
    expect(c.tickAt(1000 + 300 * TICK_MS + 50)).toBeGreaterThan(299.5);
    expect(c.tickAt(1000 + 300 * TICK_MS + 50)).toBeLessThan(300.2);
  });

  it("a single very late packet barely moves the timeline", () => {
    const c = new ServerClock();
    for (let t = 0; t < 100; t++) c.observe(t, t * TICK_MS + 50);
    const before = c.tickAt(5000);
    c.observe(100, 100 * TICK_MS + 50 + 400); // 400 ms late
    expect(Math.abs(c.tickAt(5000) - before)).toBeLessThan(0.1);
  });

  it("follows a lasting increase in latency within about 1.5 s", () => {
    const c = new ServerClock();
    for (let t = 0; t < 100; t++) c.observe(t, t * TICK_MS + 50);
    // Latency rises by 75 ms and stays there (e.g. switching to the 150 ms preset).
    for (let t = 100; t < 145; t++) c.observe(t, t * TICK_MS + 125); // 45 snapshots = 1.5 s
    const errorMs = (c.tickAt(145 * TICK_MS + 125) - 145) * TICK_MS;
    expect(Math.abs(errorMs)).toBeLessThan(5);
  });

  it("does not let jitter inside the window move the estimate much", () => {
    const c = new ServerClock();
    for (let t = 0; t < 300; t++) c.observe(t, t * TICK_MS + 50 + ((t * 7919) % 40)); // 0-39 ms jitter
    const errorMs = (c.tickAt(300 * TICK_MS + 50) - 300) * TICK_MS;
    expect(Math.abs(errorMs)).toBeLessThan(3); // tracks the fastest arrivals (+0 ms jitter)
  });
});

/**
 * The point of the whole stage, as a number. A remote player walks right at constant
 * speed. Snapshots arrive with ±20 ms jitter and 5% loss. We render at 60 FPS and record
 * how far the player moves on screen each frame. Perfectly smooth = the same distance
 * every frame.
 */
describe("smoothness under jitter and loss", () => {
  function simulate(useInterpolation: boolean) {
    let seed = 7;
    const rand = () => ((seed = (seed * 1103515245 + 12345) % 2 ** 31) / 2 ** 31);
    const speedPerTick = 220 / 30;
    const arrivals: { at: number; tick: number }[] = [];
    for (let t = 0; t < 600; t++) {
      if (rand() < 0.05) continue; // lost
      arrivals.push({ at: t * TICK_MS + 75 + (rand() * 2 - 1) * 20, tick: t });
    }
    arrivals.sort((a, b) => a.at - b.at); // jitter can reorder them

    const ip = new EntityInterpolator();
    const clock = new ServerClock();
    let latest = -1;
    let latestX = 0;
    let next = 0;
    const steps: number[] = [];
    let prevX: number | null = null;
    for (let now = 1000; now < 600 * TICK_MS; now += 1000 / 60) {
      while (next < arrivals.length && arrivals[next]!.at <= now) {
        const a = arrivals[next++]!;
        clock.observe(a.tick, a.at);
        ip.push(a.tick, [bob(a.tick * speedPerTick)]);
        if (a.tick > latest) {
          latest = a.tick;
          latestX = a.tick * speedPerTick;
        }
      }
      const x = useInterpolation ? (ip.sample(clock.tickAt(now) - 100 / TICK_MS)[0]?.x ?? null) : latestX;
      if (x !== null && prevX !== null) steps.push(x - prevX);
      prevX = x;
    }
    const mean = steps.reduce((a, b) => a + b, 0) / steps.length;
    const sd = Math.sqrt(steps.reduce((a, b) => a + (b - mean) ** 2, 0) / steps.length);
    return {
      frozenFrames: steps.filter((s) => Math.abs(s) < 1e-9).length / steps.length,
      cv: sd / mean, // relative unevenness of on-screen speed
      backwards: steps.filter((s) => s < -1e-9).length,
      ip,
    };
  }

  it("raw snapshots stutter; interpolation is smooth", () => {
    const raw = simulate(false);
    const smooth = simulate(true);
    // Raw: the player freezes on about half of all frames (30 Hz data, 60 Hz screen) and more under jitter.
    expect(raw.frozenFrames).toBeGreaterThan(0.4);
    // Interpolated: never frozen, never backwards, and nearly constant speed.
    expect(smooth.frozenFrames).toBe(0);
    expect(smooth.backwards).toBe(0);
    expect(smooth.cv).toBeLessThan(0.05);
    expect(raw.cv).toBeGreaterThan(0.8);
    // The 100 ms buffer (3 ticks) covers jitter and single losses. This stream also contains
    // three runs of 2-3 consecutive lost snapshots; those holes outlast the buffer, and
    // extrapolation bridges them for a handful of frames. Nothing ever has to freeze ("held").
    const s = smooth.ip.stats;
    expect(s.extrapolated / (s.interpolated + s.extrapolated)).toBeLessThan(0.01);
    expect(s.held).toBe(0);
    // Printed so the numbers can be quoted in docs/stage-3.md.
    console.log(
      `raw: frozen ${(raw.frozenFrames * 100).toFixed(1)}% cv ${raw.cv.toFixed(2)} | ` +
        `interpolated: frozen ${(smooth.frozenFrames * 100).toFixed(1)}% cv ${smooth.cv.toFixed(3)} ` +
        `extrapolated ${s.extrapolated}/${s.interpolated + s.extrapolated} frames, late inserted ${s.lateInserted}`,
    );
  });
});
