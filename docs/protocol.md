# LagLess wire protocol

Transport: WebSocket at `/ws`, one JSON object per text frame. Every message has a type
field `t`. (Stage 5 replaces JSON with a binary encoding; the message set stays the same.)

Coordinates are world units: the arena is 1200 × 800, origin top-left, y grows downwards.

## Client → server

| `t`     | Fields                         | Rules (enforced by `ClientMessageParser`)                                  |
|---------|--------------------------------|-----------------------------------------------------------------------------|
| `join`  | `name: string`                 | Trimmed; 1–16 chars of `A-Z a-z 0-9 space _ -`. Only once per connection.   |
| `input` | `cmds: [{seq: int, keys: int, aim?: number, view?: number}]` | 1–4 commands, oldest first, `seq` strictly increasing. Each: `seq` ≥ 1, a 32-bit integer; `keys` a bitmask using only bits 0–4. If the fire bit is set, `aim` is required (radians, in [-π, π]) and `view` is optional (finite, ≥ 0). Only after `join`. |
| `ping`  | `c: number`                    | Finite number (the client's clock). Echoed back unchanged.                 |

`keys` bits: `1` = up, `2` = down, `4` = left, `8` = right, `16` = fire.

**Shooting (Stage 4).** A command with the fire bit fires a hitscan shot at angle `aim` from
the player's position *after* that command's movement, if the player is alive and their fire
cooldown is ready (6 commands since the last shot = 5 shots/s, counted in commands the server
applied). `view` is the fractional server tick at which the client was drawing other players
(its interpolation render time). The server rewinds the other players to that moment before
testing the hit: lag compensation. It clamps `view` to at most 15 ticks (500 ms) behind its
newest snapshot. Without `view` the shot is tested against present positions.

**One command = one tick.** The client sends one `input` message every 1/30 s. Its last
command is new (the keys held during that tick); the ones before it repeat the client's
previous 3 commands (**input redundancy**, like Valve's `cl_cmdbackup`), so a lost message is
covered by the next one. The server keeps only commands with a seq it hasn't seen yet. The server moves the player for exactly one fixed timestep (1/30 s) per input, so a
client cannot claim a longer duration to move faster.

The server queues inputs per player and applies about one per tick (a jitter buffer, Stage
3): two per tick when more than 2 are waiting, at most 16 queued.

`seq` must increase. The server ignores any input whose `seq` is ≤ the last one it applied
(duplicates, reordered or replayed messages). Gaps are allowed: a lost input is just never
applied.

### Limits

- Frames over 1024 bytes are rejected at the WebSocket layer; messages over 512 chars are
  rejected before JSON parsing; nesting depth ≤ 4.
- Rate limits per connection (token buckets): NEW input commands 32/s sustained, bursts up to
  16 (repeats are free, so redundancy can't be used to move faster); input messages
  separately 32/s, bursts up to 16; `join`
  and `ping` share 5/s with bursts up to 5. Inputs over the limit are silently dropped.
- Each malformed or disallowed message gets an `error` reply. The 5th one closes the
  connection.
- A connection that sends nothing for 15 s is closed. The client pings every 500 ms.
- At most 32 players. A `join` beyond that gets `error: server full` and the connection closes.

## Server → client

| `t`        | Fields                                                                                  | When                         |
|------------|-----------------------------------------------------------------------------------------|------------------------------|
| `welcome`  | `id`, `tickRate`, `arenaWidth`, `arenaHeight`, `playerRadius`, `playerSpeed`, `maxHealth`, `fireCooldown`, `shotRange`, `respawnTicks` | Once, in reply to `join`      |
| `snapshot` | `tick`, `players: [{id, name, x, y, seq, hp, k, d}]`, `shots?: [...]`                    | Every tick (30/s)            |
| `pong`     | `c` (copied from the ping)                                                               | In reply to `ping`            |
| `stats`    | `tickRate` (measured), `tickMsAvg`, `tickMsMax`, `players`, `inputsRateLimited`, `inputsStale` | Once a second |
| `error`    | `msg`                                                                                   | After a rejected message      |

- `snapshot.players[i].seq` is the last input sequence number the server applied for that
  player. Stage 2 uses it for server reconciliation.
- `hp` is health (0 = down; a player respawns 60 ticks = 2 s later at full health), `k` and
  `d` are kills and deaths.
- `shots` (only present if any shot was resolved this tick): `{by, seq, x1, y1, x2, y2, rw?,
  hit?, kill?, hx?, hy?, nx?, ny?}`. `by`/`seq` identify the shooter and the command that
  fired; `x1,y1 → x2,y2` is the tracer (to the hit point, or full range on a miss); `rw` is how
  many ms the targets were rewound (absent: not lag-compensated). On a hit: `hit` = victim id,
  `kill` = whether it eliminated them, `hx,hy` = the victim's rewound position (what the
  shooter saw), `nx,ny` = where the victim really was on the server at that moment. Shots are
  events: if a snapshot is lost, so are its shots (health, being state, is correct again in
  the next snapshot).
- `tick` increases by 1 every tick. Clients drop any snapshot whose `tick` is not newer than
  the last one they saw.
- Snapshots and stats may be dropped for a slow client (one whose outbound buffer is over
  64 KB). `welcome`, `pong` and `error` are always sent.

## HTTP

`GET /health` → `200 ok` (for hosting health checks). Any other non-WebSocket path → 404.
