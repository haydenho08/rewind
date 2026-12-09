// Wire protocol (JSON until Stage 5). The full spec with rules lives in docs/protocol.md.

// ---- client -> server ----
export type JoinMsg = { t: "join"; name: string };
/** One command. `aim` (radians) is required when keys has FIRE; `view` (render tick seen) asks for lag compensation. */
export type WireCmd = { seq: number; keys: number; aim?: number; view?: number };
/**
 * Input redundancy (Valve's cl_cmdbackup): the newest command last, preceded by up to 3
 * recent ones repeated, so a lost message is covered by the next one.
 */
export type InputMsg = { t: "input"; cmds: WireCmd[] };
export type PingMsg = { t: "ping"; c: number };
export type ClientMsg = JoinMsg | InputMsg | PingMsg;

// ---- server -> client ----
export type WelcomeMsg = {
  t: "welcome";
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
};
/** hp = health (0 = down, waiting to respawn), k = kills, d = deaths. */
export type PlayerSnap = { id: number; name: string; x: number; y: number; seq: number; hp: number; k: number; d: number };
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
export type SnapshotMsg = { t: "snapshot"; tick: number; players: PlayerSnap[]; shots?: ShotSnap[] };
export type PongMsg = { t: "pong"; c: number };
export type StatsMsg = {
  t: "stats";
  tickRate: number;
  tickMsAvg: number;
  tickMsMax: number;
  players: number;
  /** Server-wide totals of inputs the server refused (each one causes a misprediction). */
  inputsRateLimited: number;
  inputsStale: number;
};
export type ErrorMsg = { t: "error"; msg: string };
export type ServerMsg = WelcomeMsg | SnapshotMsg | PongMsg | StatsMsg | ErrorMsg;
