import { PRESETS, type NetConditions, type NetworkSimulator } from "../net/netsim";
import type { NetcodeSettings } from "../settings";

/** Wires the network-simulator sliders and preset buttons to the simulator. */
export function mountNetPanel(root: HTMLElement, sim: NetworkSimulator): void {
  const sliders: { key: keyof NetConditions; label: string; max: number; step: number; unit: string }[] = [
    { key: "latencyMs", label: "Latency (RTT)", max: 500, step: 10, unit: "ms" },
    { key: "jitterMs", label: "Jitter (±, one way)", max: 100, step: 1, unit: "ms" },
    { key: "lossPct", label: "Packet loss (each way)", max: 30, step: 0.5, unit: "%" },
  ];

  root.innerHTML = `<h2>Network simulator</h2>`;
  const inputs = new Map<keyof NetConditions, { input: HTMLInputElement; value: HTMLSpanElement }>();

  for (const s of sliders) {
    const row = document.createElement("label");
    row.className = "slider";
    row.innerHTML = `<span class="name">${s.label}</span><span class="value"></span>
      <input type="range" min="0" max="${s.max}" step="${s.step}">`;
    const input = row.querySelector("input")!;
    const value = row.querySelector<HTMLSpanElement>(".value")!;
    input.addEventListener("input", () => {
      sim.set({ ...sim.conditions, [s.key]: Number(input.value) });
      sync();
    });
    inputs.set(s.key, { input, value });
    root.appendChild(row);
  }

  const presets = document.createElement("div");
  presets.className = "presets";
  for (const [name, c] of Object.entries(PRESETS)) {
    const b = document.createElement("button");
    b.textContent = name;
    b.addEventListener("click", () => {
      sim.set(c);
      sync();
    });
    presets.appendChild(b);
  }
  root.appendChild(presets);

  function sync(): void {
    for (const s of sliders) {
      const el = inputs.get(s.key)!;
      el.input.value = String(sim.conditions[s.key]);
      el.value.textContent = `${sim.conditions[s.key]} ${s.unit}`;
    }
  }
  sync();
}

type BoolKey = { [K in keyof NetcodeSettings]: NetcodeSettings[K] extends boolean ? K : never }[keyof NetcodeSettings];

/** Toggles for the netcode techniques. Mutates `settings` in place and calls onChange. */
export function mountNetcodePanel(root: HTMLElement, settings: NetcodeSettings, onChange: () => void): void {
  const options: { key: BoolKey; label: string; hint: string; requires?: BoolKey }[] = [
    { key: "prediction", label: "Client-side prediction", hint: "move your player immediately" },
    { key: "reconciliation", label: "Server reconciliation", hint: "replay unacked inputs on each snapshot", requires: "prediction" },
    { key: "interpolation", label: "Entity interpolation", hint: "draw others in the past, blended" },
    { key: "extrapolation", label: "Extrapolate when starved", hint: "guess ahead ≤100 ms if snapshots run out", requires: "interpolation" },
    { key: "showServerGhost", label: "Show server ghosts", hint: "outlines = latest raw snapshot positions" },
    { key: "inputRedundancy", label: "Input redundancy", hint: "resend the last 3 commands with each input" },
    { key: "lagCompensation", label: "Lag compensation", hint: "server rewinds targets to what you saw" },
    { key: "showHitboxes", label: "Show hit judgement", hint: "red = you saw, blue = server rewound, grey = real" },
  ];
  root.innerHTML = `<h2>Netcode</h2>`;
  const boxes = new Map<BoolKey, HTMLInputElement>();
  for (const o of options) {
    const row = document.createElement("label");
    row.className = "check";
    row.innerHTML = `<input type="checkbox"><span><b></b><small></small></span>`;
    row.querySelector("b")!.textContent = o.label;
    row.querySelector("small")!.textContent = o.hint;
    const box = row.querySelector("input")!;
    box.checked = settings[o.key];
    box.addEventListener("change", () => {
      settings[o.key] = box.checked;
      sync();
      onChange();
    });
    boxes.set(o.key, box);
    root.appendChild(row);
  }

  const delay = document.createElement("label");
  delay.className = "slider";
  delay.innerHTML = `<span class="name">Interpolation delay</span><span class="value"></span>
    <input type="range" min="0" max="300" step="10">`;
  const delayInput = delay.querySelector("input")!;
  const delayValue = delay.querySelector<HTMLSpanElement>(".value")!;
  delayInput.addEventListener("input", () => {
    settings.interpDelayMs = Number(delayInput.value);
    sync();
    onChange();
  });
  root.appendChild(delay);

  // A dependent option only means something when the technique it builds on is on.
  function sync(): void {
    for (const o of options) if (o.requires) boxes.get(o.key)!.disabled = !settings[o.requires];
    delayInput.value = String(settings.interpDelayMs);
    delayValue.textContent = `${settings.interpDelayMs} ms`;
    delayInput.disabled = !settings.interpolation;
  }
  sync();
}

export type ScoreRow = { name: string; kills: number; deaths: number; mine: boolean };

/** Scoreboard, most kills first. textContent only: names come from other players. */
export function renderScoreboard(root: HTMLElement, rows: readonly ScoreRow[]): void {
  const title = document.createElement("h2");
  title.textContent = "Scoreboard";
  const table = document.createElement("table");
  const head = document.createElement("tr");
  for (const h of ["Player", "K", "D"]) {
    const th = document.createElement("th");
    th.textContent = h;
    head.appendChild(th);
  }
  table.appendChild(head);
  const sorted = [...rows].sort((a, b) => b.kills - a.kills || a.deaths - b.deaths || a.name.localeCompare(b.name));
  for (const r of sorted) {
    const tr = document.createElement("tr");
    if (r.mine) tr.className = "mine";
    for (const v of [r.name, String(r.kills), String(r.deaths)]) {
      const td = document.createElement("td");
      td.textContent = v;
      tr.appendChild(td);
    }
    table.appendChild(tr);
  }
  root.replaceChildren(title, table);
}

/** Renders key/value rows into the overlay. Rebuilt a few times per second, not every frame. */
export function renderOverlay(root: HTMLElement, rows: [string, string][]): void {
  // textContent, not innerHTML: values can include text from the network.
  root.replaceChildren(
    ...rows.map(([k, v]) => {
      const row = document.createElement("div");
      const key = document.createElement("span");
      const val = document.createElement("b");
      key.textContent = k;
      val.textContent = v;
      row.append(key, val);
      return row;
    }),
  );
}
