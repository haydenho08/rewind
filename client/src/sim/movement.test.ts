import { describe, expect, it } from "vitest";
import vectors from "../../../shared/test-vectors/movement.json";
import { DT } from "./config";
import { step } from "./movement";

// Same file the Java test (sim/MovementVectorsTest.java) checks. Passing on both sides means
// client prediction and the authoritative server compute identical positions.
describe("movement matches the Java server bit-for-bit", () => {
  it("uses the same timestep", () => {
    expect(vectors.dt).toBe(DT);
  });

  vectors.cases.forEach((c, i) => {
    it(`case ${i}`, () => {
      let x = c.x;
      let y = c.y;
      c.keys.forEach((keys, s) => {
        ({ x, y } = step(x, y, keys, DT));
        const [ex, ey] = c.expected[s]!;
        // toBe uses Object.is: exact equality, no tolerance.
        expect(x, `x at step ${s}`).toBe(ex);
        expect(y, `y at step ${s}`).toBe(ey);
      });
    });
  });
});
