import { DT } from "./sim/config";
import { step, type Vec } from "./sim/movement";

export type InputCmd = { seq: number; keys: number };

export type PredictionSettings = {
  /** Apply our own inputs locally right away instead of waiting for the server. */
  prediction: boolean;
  /** When server state arrives, replay the inputs it hasn't processed yet. */
  reconciliation: boolean;
};

/**
 * Client-side prediction + server reconciliation for the LOCAL player (Gambetta parts 2-3).
 *
 * Prediction: every input is applied to our own copy of the player immediately with the
 * same deterministic `step()` the server uses, so the player responds with zero delay.
 *
 * Reconciliation: the server's snapshot is authoritative but OLD. It reflects inputs up to
 * `ack` (the last seq the server applied), while we have already predicted further. So we:
 *   1. drop every pending input with seq <= ack (the server has it baked in),
 *   2. reset to the server's position,
 *   3. re-apply (replay) the remaining pending inputs on top.
 * If the server processed the same inputs we did, the replayed result equals what we already
 * predicted, so nothing visibly changes. If the server disagreed (an input was lost or
 * rate-limited, or we hit something we didn't know about), we smoothly adopt the server's
 * version of history, corrected by our newer inputs.
 *
 * Pure (no DOM, no sockets, no clocks) so it can be unit-tested directly.
 */
export class Predictor {
  /** Inputs sent but not yet acknowledged by the server, oldest first. */
  private pending: InputCmd[] = [];
  private predicted: Vec | null = null;
  private lastAck = 0;
  /** The server says we're down: nothing to predict until we respawn. */
  private dead = false;

  /** Corrections larger than this count as a misprediction (floating-point exact match expected). */
  static readonly EPSILON = 1e-9;
  /** Upper bound on unacknowledged inputs we keep (about 8.5 s): don't grow forever if the server stalls. */
  static readonly MAX_PENDING = 256;

  corrections = 0;
  lastCorrection = 0;

  constructor(public settings: PredictionSettings) {}

  /** Where to draw our own player, or null before the first server state. */
  get position(): Vec | null {
    return this.predicted;
  }

  get pendingCount(): number {
    return this.pending.length;
  }

  /** Called once per input tick, right when the input is sent to the server. */
  applyLocalInput(cmd: InputCmd): void {
    this.pending.push(cmd);
    if (this.pending.length > Predictor.MAX_PENDING) this.pending.shift();
    // While down the server ignores our movement, so predicting it would only be undone.
    if (this.settings.prediction && this.predicted && !this.dead) {
      this.predicted = step(this.predicted.x, this.predicted.y, cmd.keys, DT);
    }
  }

  /**
   * Called with our player's authoritative state from each snapshot.
   * @param ack the last input seq the server applied for us
   * @param alive false while we're down (Stage 4): we stay where we fell
   */
  onServerState(server: Vec, ack: number, alive = true): void {
    // An out-of-order snapshot can carry an older ack. Ignoring it keeps us from replaying
    // inputs that were already dropped. (Snapshots are also filtered by tick upstream.)
    if (ack < this.lastAck) return;
    this.lastAck = ack;

    // 1. Discard everything the server has already processed.
    while (this.pending.length > 0 && this.pending[0]!.seq <= ack) this.pending.shift();

    // Death and respawn are server decisions we can't predict; they snap us, and that's not a
    // misprediction. Inputs still pending at respawn are ones the server will apply AFTER
    // respawning, so replaying them from the spawn point below is exactly right.
    const wasAlive = !this.dead;
    const lifeChanged = wasAlive !== alive;
    this.dead = !alive;

    if (!this.settings.prediction || !alive) {
      // Naive mode (Stage 1), or down: just show the server's position.
      this.predicted = { ...server };
      return;
    }

    const before = this.predicted;
    // 2. Rewind to the authoritative state...
    let state: Vec = { ...server };
    // 3. ...and replay the inputs the server hasn't seen yet.
    if (this.settings.reconciliation) {
      for (const cmd of this.pending) state = step(state.x, state.y, cmd.keys, DT);
    }
    // Without reconciliation we just accept the old server position: Gambetta's
    // "prediction without reconciliation" demo, which snaps the player backwards.

    if (before && !lifeChanged) {
      const err = Math.hypot(state.x - before.x, state.y - before.y);
      if (err > Predictor.EPSILON) {
        this.corrections++;
        this.lastCorrection = err;
      }
    }
    this.predicted = state;
  }
}
