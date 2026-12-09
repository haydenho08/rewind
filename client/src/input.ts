import { Keys } from "./sim/config";

const BINDINGS: Record<string, number> = {
  KeyW: Keys.UP,
  ArrowUp: Keys.UP,
  KeyS: Keys.DOWN,
  ArrowDown: Keys.DOWN,
  KeyA: Keys.LEFT,
  ArrowLeft: Keys.LEFT,
  KeyD: Keys.RIGHT,
  ArrowRight: Keys.RIGHT,
};

/** Tracks which movement keys are currently held, as a bitmask. */
export class KeyboardInput {
  private held = new Set<string>();

  constructor(target: Window = window) {
    target.addEventListener("keydown", (e) => {
      if (!(e.code in BINDINGS)) return;
      if ((e.target as HTMLElement | null)?.tagName === "INPUT") return;
      e.preventDefault(); // stop arrow keys from scrolling the page
      this.held.add(e.code);
    });
    target.addEventListener("keyup", (e) => this.held.delete(e.code));
    // If the window loses focus we never see the keyup: clear everything so the
    // player doesn't keep running forever ("stuck key" bug).
    target.addEventListener("blur", () => this.held.clear());
  }

  keys(): number {
    let mask = 0;
    for (const code of this.held) mask |= BINDINGS[code] ?? 0;
    return mask;
  }
}
