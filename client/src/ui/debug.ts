import { PRESETS, type NetConditions, type NetworkSimulator } from "../net/netsim";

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
