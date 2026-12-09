// Dev helper: headless bots that join the server and walk around, so you have remote players
// to watch while testing interpolation with a single browser window.
//
//   npm run bot                 -> 1 bot walking a square
//   npm run bot -- 3            -> 3 bots
//   npm run bot -- 2 ws://host:8080/ws
//
// Uses Node's built-in WebSocket (Node 22+). Connects straight to the server, bypassing the
// browser's network simulator, so bots have a clean connection and any choppiness you see is
// on YOUR side. (Stage 5 replaces this with a Java load-testing bot.)

const count = Number(process.argv[2] ?? 1);
const url = process.argv[3] ?? "ws://localhost:8080/ws";
const TICK_MS = 1000 / 30;
const KEYS = { UP: 1, DOWN: 2, LEFT: 4, RIGHT: 8 };
// A square with a diagonal shortcut: straight lines, sharp turns and a stop, which are the
// cases where interpolation (and its 100 ms of delay) is easiest to see.
const ROUTE = [
  [KEYS.RIGHT, 60], [KEYS.DOWN, 40], [KEYS.LEFT, 60], [KEYS.UP | KEYS.RIGHT, 30], [0, 15], [KEYS.UP | KEYS.LEFT, 10],
];

for (let i = 0; i < count; i++) startBot(i);

function startBot(i) {
  const ws = new WebSocket(url);
  let seq = 0;
  let step = i * 20; // de-synchronise bots
  ws.onopen = () => ws.send(JSON.stringify({ t: "join", name: `bot${i + 1}` }));
  ws.onmessage = (e) => {
    const m = JSON.parse(e.data);
    if (m.t === "welcome") {
      console.log(`bot${i + 1} joined as player ${m.id}`);
      // Schedule against absolute deadlines, not setInterval: Node's setInterval drifts late
      // after every run, so the bot sent only ~28.4 inputs/s while the server consumes 30/s.
      // No jitter buffer can make up a rate deficit; the player would stall every ~0.6 s.
      let next = performance.now();
      const loop = () => {
        if (ws.readyState !== WebSocket.OPEN) return;
        ws.send(JSON.stringify({ t: "input", seq: ++seq, keys: keysAt(step++) }));
        next += TICK_MS;
        setTimeout(loop, Math.max(0, next - performance.now()));
      };
      loop();
    } else if (m.t === "error") {
      console.warn(`bot${i + 1}: server error: ${m.msg}`);
    }
  };
  ws.onclose = (e) => {
    console.log(`bot${i + 1} disconnected (${e.code})`);
    process.exitCode = 1;
  };
}

function keysAt(step) {
  const total = ROUTE.reduce((a, [, n]) => a + n, 0);
  let s = step % total;
  for (const [keys, n] of ROUTE) {
    if (s < n) return keys;
    s -= n;
  }
  return 0;
}
