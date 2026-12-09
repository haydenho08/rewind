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
};

const KEY = "lagless.netcode";
const DEFAULTS: NetcodeSettings = {
  prediction: true,
  reconciliation: true,
  interpolation: true,
  extrapolation: true,
  interpDelayMs: 100,
  showServerGhost: false,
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
