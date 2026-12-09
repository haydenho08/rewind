import { describe, expect, it } from "vitest";
import { PLAYER_RADIUS as R, SHOT_RANGE } from "./config";
import { rayCircle, trace } from "./hitscan";

// Same cases as HitscanTest.java, so both ports agree on what counts as a hit.
describe("hitscan", () => {
  it("hits the near side of the circle", () => {
    expect(rayCircle(0, 0, 1, 0, 100, 0, R)).toBeCloseTo(100 - R, 9);
  });
  it("counts a tangent touch, misses just beside, ignores targets behind", () => {
    expect(rayCircle(0, 0, 1, 0, 100, R, R)).toBeCloseTo(100, 9);
    expect(rayCircle(0, 0, 1, 0, 100, R + 0.01, R)).toBe(Infinity);
    expect(rayCircle(0, 0, 1, 0, -100, 0, R)).toBe(Infinity);
    expect(rayCircle(0, 0, 1, 0, 5, 5, R)).toBe(0);
  });
  it("returns the nearest target, skips the shooter, respects range", () => {
    const targets = [{ id: 1, x: 0, y: 0 }, { id: 2, x: 300, y: 0 }, { id: 3, x: 200, y: 0 }];
    expect(trace(0, 0, 0, SHOT_RANGE, 1, targets)?.targetId).toBe(3);
    expect(trace(0, 0, Math.PI / 2, 1000, 1, [{ id: 2, x: 0, y: 500 }])).not.toBeNull();
    expect(trace(0, 0, Math.PI / 2, 400, 1, [{ id: 2, x: 0, y: 500 }])).toBeNull();
  });
});
