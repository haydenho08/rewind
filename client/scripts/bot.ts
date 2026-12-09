// Dev helper: headless bots that join the server and walk around, so you have remote players
// to watch while testing interpolation with a single browser window.
//
//   npm run bot                 -> 1 bot walking a square
//   npm run bot -- 3            -> 3 bots
//   npm run bot -- 2 ws://host:8080/ws
//   npm run bot -- 2 --shoot    -> bots also shoot at the nearest player (with some aim error)
//
// Uses Node's built-in WebSocket and TypeScript support (Node 23.6+), so it shares the browser's
// binary codec (src/net/codec.ts) instead of a third copy. Connects straight to the server,
// bypassing the browser's network simulator, so bots have a clean connection and any
// choppiness you see is on YOUR side. Load testing uses the Java bot in loadtest/ instead.

import { encodeInput, SnapshotDecoder } from "../src/net/codec.ts";
import type { SnapshotMsg, WireCmd } from "../src/net/protocol.ts";

const args = process.argv.slice(2);
const shoot = args.includes("--shoot");
const positional = args.filter((a) => !a.startsWith("--"));
const count = Number(positional[0] ?? 1);
const url = positional[1] ?? "ws://localhost:8080/ws";
const TICK_MS = 1000 / 30;
const KEYS = { UP: 1, DOWN: 2, LEFT: 4, RIGHT: 8, FIRE: 16 };
const FIRE_COOLDOWN_CMDS = 6; // same rule as the server: 5 shots/s
const BOT_RANGE = 600; // only shoot at players this close
const AIM_ERROR = 0.12; // radians, +-: bots are beatable
// A square with a diagonal shortcut: straight lines, sharp turns and a stop, which are the
// cases where interpolation (and its 100 ms of delay) is easiest to see.
const ROUTE: [number, number][] = [
  [KEYS.RIGHT, 60], [KEYS.DOWN, 40], [KEYS.LEFT, 60], [KEYS.UP | KEYS.RIGHT, 30], [0, 15], [KEYS.UP | KEYS.LEFT, 10],
];

for (let i = 0; i < count; i++) startBot(i);

function startBot(i: number) {
  const ws = new WebSocket(url);
  ws.binaryType = "arraybuffer";
  const snapshots = new SnapshotDecoder(); // delta snapshots, acked in every input
  let seq = 0;
  let step = i * 20; // de-synchronise bots
  let myId = 0;
  let latest: SnapshotMsg | null = null; // newest snapshot: bots don't interpolate, they aim at raw positions
  let cooldown = 0;
  let recent: WireCmd[] = []; // input redundancy: repeat the last 3 commands in each message
  ws.onopen = () => ws.send(JSON.stringify({ t: "join", name: `bot${i + 1}` }));
  ws.onmessage = (e: MessageEvent<string | ArrayBuffer>) => {
    if (typeof e.data !== "string") {
      const snap = snapshots.decode(e.data);
      if (snap && (!latest || snap.tick > latest.tick)) latest = snap;
      return;
    }
    const m = JSON.parse(e.data);
    if (m.t === "welcome") {
      myId = m.id;
      console.log(`bot${i + 1} joined as player ${m.id}${shoot ? " (shooting)" : ""}`);
      // Schedule against absolute deadlines, not setInterval: Node's setInterval drifts late
      // after every run, so the bot sent only ~28.4 inputs/s while the server consumes 30/s.
      // No jitter buffer can make up a rate deficit; the player would stall every ~0.6 s.
      let next = performance.now();
      const loop = () => {
        if (ws.readyState !== WebSocket.OPEN) return;
        const cmd: WireCmd = { seq: ++seq, ...command(keysAt(step++)) };
        ws.send(encodeInput(snapshots.newestTick, [...recent, cmd]));
        recent = [...recent, cmd].slice(-3);
        next += TICK_MS;
        setTimeout(loop, Math.max(0, next - performance.now()));
      };
      loop();
    } else if (m.t === "error") {
      console.warn(`bot${i + 1}: server error: ${m.msg}`);
    }
  };
  ws.onclose = (e: CloseEvent) => {
    console.log(`bot${i + 1} disconnected (${e.code})`);
    process.exitCode = 1;
  };

  /** Movement keys plus, in --shoot mode, a shot at the nearest living player. */
  function command(keys: number): Omit<WireCmd, "seq"> {
    const me = latest?.players.find((p) => p.id === myId);
    if (!shoot || !me || me.hp <= 0) return { keys };
    if (cooldown > 0) cooldown--;
    if (cooldown > 0) return { keys };
    let target: { x: number; y: number } | null = null;
    let best = BOT_RANGE;
    for (const p of latest.players) {
      const d = Math.hypot(p.x - me.x, p.y - me.y);
      if (p.id !== myId && p.hp > 0 && d < best) [target, best] = [p, d];
    }
    if (!target) return { keys };
    cooldown = FIRE_COOLDOWN_CMDS;
    const aim = Math.atan2(target.y - me.y, target.x - me.x) + (Math.random() * 2 - 1) * AIM_ERROR;
    const wrapped = Math.fround(Math.atan2(Math.sin(aim), Math.cos(aim))); // inside [-pi, pi], float32 like the wire
    // view = the snapshot tick the bot aimed with, so lag compensation treats it fairly too.
    return { keys: keys | KEYS.FIRE, aim: wrapped, view: latest!.tick };
  }
}

function keysAt(step: number): number {
  const total = ROUTE.reduce((a, [, n]) => a + n, 0);
  let s = step % total;
  for (const [keys, n] of ROUTE) {
    if (s < n) return keys;
    s -= n;
  }
  return 0;
}
