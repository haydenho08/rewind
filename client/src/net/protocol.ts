// Wire protocol. Inputs and snapshots are binary (net/codec.ts); the rare control messages are
// JSON. The full spec lives in docs/protocol.md. The full spec with rules lives in docs/protocol.md.

// ---- client -> server ----
/** `room` is optional: without it the server picks the first room with a free seat. */
export type JoinMsg = { t: "join"; name: string; room?: number };
/** One command. `aim` (radians) is required when keys has FIRE; `view` (render tick seen) asks for lag compensation. */
export type WireCmd = { seq: number; keys: number; aim?: number; view?: number };
export type PingMsg = { t: "ping"; c: number };
/** JSON control messages. Inputs are binary: see encodeInput in net/codec.ts. */
export type ClientMsg = JoinMsg | PingMsg;

// ---- server -> client ----
export type WelcomeMsg = {
  t: "welcome";
  room: number;
  id: number;
  tickRate: number;
  arenaWidth: number;
  arenaHeight: number;
  playerRadius: number;
  playerSpeed: number;
  maxHealth: number;
  fireCooldown: number;
  shotRange: number;
  respawnTicks: number;
  positionScale: number;
};
/** hp = health (0 = down, waiting to respawn), k = kills, d = deaths. */
export type PlayerSnap = { id: number; name: string; x: number; y: number; hp: number; k: number; d: number };
/**
 * A shot the server resolved this tick. x1,y1 -> x2,y2 is the tracer. rw = ms the targets were
 * rewound (absent: not lag-compensated). On a hit: hit = victim id, hx,hy = victim's position
 * as rewound (what the shooter saw), nx,ny = where the victim really was on the server.
 */
export type ShotSnap = {
  by: number;
  seq: number;
  x1: number;
  y1: number;
  x2: number;
  y2: number;
  rw?: number;
  hit?: number;
  kill?: boolean;
  hx?: number;
  hy?: number;
  nx?: number;
  ny?: number;
};
/**
 * A decoded binary snapshot. `ack` is the last of OUR input seqs the server applied (it's in
 * the per-client header, Stage 5). `baseline` is the tick it was delta-encoded against (0 =
 * full), `bytes` its size on the wire.
 */
export type SnapshotMsg = {
  t: "snapshot";
  tick: number;
  baseline: number;
  ack: number;
  players: PlayerSnap[];
  shots: ShotSnap[];
  bytes: number;
};
export type PongMsg = { t: "pong"; c: number };
export type StatsMsg = {
  t: "stats";
  tickRate: number;
  tickMsAvg: number;
  tickMsMax: number;
  /** Our room's numbers: each room has its own game loop (Stage 5). */
  room: number;
  players: number;
  /** Snapshot bytes per second this room sends to all its players. */
  bytesOut: number;
  /** The whole server process's CPU use, as a % of all cores. */
  cpuPct: number;
  /** Server-wide totals of inputs the server refused (each one causes a misprediction). */
  inputsRateLimited: number;
  inputsStale: number;
};
export type ErrorMsg = { t: "error"; msg: string };
export type ServerMsg = WelcomeMsg | SnapshotMsg | PongMsg | StatsMsg | ErrorMsg;
