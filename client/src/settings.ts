import type { PredictionSettings } from "./prediction";

/** Netcode feature toggles, so each technique can be switched off to feel the difference. */
export type NetcodeSettings = PredictionSettings & {
  /** Draw other players in the past, blended between snapshots (Stage 3). */
  interpolation: boolean;
  /** When snapshots run out, keep moving others along their last velocity briefly. */
  extrapolation: boolean;
  /** How far in the past other players are drawn. Valve's default cl_interp is 100 ms. */
  interpDelayMs: number;
  /** Draw outlines at the latest authoritative (raw snapshot) positions. */
  showServerGhost: boolean;
  /** Send the render tick with each shot so the server rewinds targets to what we saw (Stage 4). */
  lagCompensation: boolean;
  /** Repeat the last 3 commands in every input message, so a lost message costs nothing. */
  inputRedundancy: boolean;
  /** After each hit, draw what we saw vs the server's rewound hitbox vs where the victim really was. */
  showHitboxes: boolean;
};

const KEY = "rewind.netcode";
const DEFAULTS: NetcodeSettings = {
  prediction: true,
  reconciliation: true,
  interpolation: true,
  extrapolation: true,
  interpDelayMs: 100,
  showServerGhost: false,
  lagCompensation: true,
  inputRedundancy: true,
  showHitboxes: true,
};

export function loadSettings(): NetcodeSettings {
  const out = { ...DEFAULTS };
  try {
    const raw = JSON.parse(localStorage.getItem(KEY) ?? "{}") as Record<string, unknown>;
    for (const k of Object.keys(DEFAULTS) as (keyof NetcodeSettings)[]) {
      // Only accept stored values of the right type; anything else falls back to the default.
      if (typeof raw[k] === typeof DEFAULTS[k]) (out as Record<string, unknown>)[k] = raw[k];
    }
  } catch {
    // corrupt storage: use defaults
  }
  return out;
}

export function saveSettings(s: NetcodeSettings): void {
  localStorage.setItem(KEY, JSON.stringify(s));
}

/**
 * Settings for normal play (no ?debug): every technique on, debug drawing off, and nothing
 * read from storage, so a toggle left off in a debug session can't make the real game feel
 * broken.
 */
export function playSettings(): NetcodeSettings {
  return { ...DEFAULTS, showHitboxes: false };
}
