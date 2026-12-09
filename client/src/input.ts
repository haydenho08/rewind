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

/**
 * Mouse aim and trigger. The cursor is kept in WORLD units (the canvas is scaled to fit the
 * window), so aiming doesn't depend on window size.
 */
export class MouseInput {
  /** Cursor position in world units, or null until the mouse first moves over the canvas. */
  world: { x: number; y: number } | null = null;
  /** Left button held. */
  down = false;

  constructor(canvas: HTMLCanvasElement, arenaWidth: number, arenaHeight: number) {
    const track = (e: MouseEvent) => {
      const r = canvas.getBoundingClientRect();
      this.world = {
        x: ((e.clientX - r.left) / r.width) * arenaWidth,
        y: ((e.clientY - r.top) / r.height) * arenaHeight,
      };
    };
    canvas.addEventListener("mousemove", track);
    canvas.addEventListener("mousedown", (e) => {
      if (e.button !== 0) return;
      track(e);
      this.down = true;
      e.preventDefault(); // don't start a text selection while firing
    });
    window.addEventListener("mouseup", (e) => e.button === 0 && (this.down = false));
    window.addEventListener("blur", () => (this.down = false)); // same "stuck key" problem as the keyboard
  }
}
