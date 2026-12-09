import type { PredictionSettings } from "./prediction";

/** Netcode feature toggles, so each technique can be switched off to feel the difference. */
export type NetcodeSettings = PredictionSettings & {
  /** Draw an outline where the server last said our player was. */
  showServerGhost: boolean;
};

const KEY = "lagless.netcode";
const DEFAULTS: NetcodeSettings = { prediction: true, reconciliation: true, showServerGhost: false };

export function loadSettings(): NetcodeSettings {
  try {
    const raw = JSON.parse(localStorage.getItem(KEY) ?? "{}") as Partial<NetcodeSettings>;
    const out = { ...DEFAULTS };
    for (const k of Object.keys(DEFAULTS) as (keyof NetcodeSettings)[]) {
      if (typeof raw[k] === "boolean") out[k] = raw[k];
    }
    return out;
  } catch {
    return { ...DEFAULTS };
  }
}

export function saveSettings(s: NetcodeSettings): void {
  localStorage.setItem(KEY, JSON.stringify(s));
}
