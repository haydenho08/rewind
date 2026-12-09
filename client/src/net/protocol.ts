// Wire protocol, Stage 1 (JSON). The full spec with rules lives in docs/protocol.md.

// ---- client -> server ----
export type JoinMsg = { t: "join"; name: string };
export type InputMsg = { t: "input"; seq: number; keys: number };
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
};
export type PlayerSnap = { id: number; name: string; x: number; y: number; seq: number };
export type SnapshotMsg = { t: "snapshot"; tick: number; players: PlayerSnap[] };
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
