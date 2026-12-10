// Drives headless Chrome over the DevTools Protocol: join, then record three netcode modes.
import { readFileSync } from "node:fs";
// Usage: node tools/gif/cdp-record.mjs [devtools-port]
const port = process.argv[2] ?? "9333";
let target;
for (let i = 0; i < 50 && !target; i++) {
  try {
    const list = await (await fetch(`http://127.0.0.1:${port}/json`)).json();
    target = list.find((t) => t.type === "page" && t.url.includes("5173"));
  } catch {}
  if (!target) await new Promise((r) => setTimeout(r, 300));
}
if (!target) throw new Error("no page");
const ws = new WebSocket(target.webSocketDebuggerUrl);
await new Promise((r) => (ws.onopen = r));
let id = 0;
const pending = new Map();
ws.onmessage = (e) => { const m = JSON.parse(e.data); if (m.id && pending.has(m.id)) pending.get(m.id)(m); };
const call = (method, params) => new Promise((res) => { const i = ++id; pending.set(i, res); ws.send(JSON.stringify({ id: i, method, params })); });
const evaluate = async (expression) => {
  const r = await call("Runtime.evaluate", { expression, awaitPromise: true, returnByValue: true });
  if (r.result?.exceptionDetails) throw new Error(JSON.stringify(r.result.exceptionDetails));
  return r.result?.result?.value;
};
await call("Page.reload", {}); // fresh page: the previous run's player leaves
await new Promise((r) => setTimeout(r, 3000));
console.log(await evaluate(`document.querySelector('#name').value='you'; document.querySelector('#join').requestSubmit(); new Promise(r=>setTimeout(()=>r(window.lagless.status + ' players=' + window.lagless.players.length), 2000))`));
await evaluate(readFileSync(new URL("./recorder.js", import.meta.url), "utf8"));
const runs = [
  ["a_naive", "Naive (server only)", { prediction: false, reconciliation: false, interpolation: false }],
  ["b_predicted", "+ Prediction & reconciliation", { prediction: true, reconciliation: true, interpolation: false }],
  ["c_interpolated", "+ Entity interpolation", { prediction: true, reconciliation: true, interpolation: true }],
];
for (const [run, label, s] of runs) console.log(JSON.stringify(await evaluate(`window.__record(${JSON.stringify(run)}, ${JSON.stringify(label)}, ${JSON.stringify(s)})`)));
console.log(await evaluate(`JSON.stringify({me: window.lagless.players.find(p => p.id === window.lagless.myId), corrections: window.lagless.predictor.corrections})`));
ws.close();
