# Rewind wire protocol

Transport: WebSocket at `/ws`. Two kinds of frames (Stage 5):

- **Binary frames** for the two high-rate messages: `input` (client → server, 30/s) and
  `snapshot` (server → client, 30/s). Layouts below; all numbers big-endian.
- **Text frames** with one JSON object for the rare control messages (`join`, `ping`, `welcome`,
  `pong`, `stats`, `error`). Every one has a type field `t`. Readability is worth more than
  bytes at one message a second.

Coordinates are world units: the arena is 1200 × 800, origin top-left, y grows downwards. The
simulation keeps positions on a 1/32-unit grid (`positionScale` = 32), so the 16-bit fixed-point
positions in snapshots are exact, not rounded.

Both codecs exist twice, in Java (`server/.../protocol/SnapshotCodec.java`, `InputCodec.java`)
and TypeScript (`client/src/net/codec.ts`). Both are checked byte for byte against
`shared/test-vectors/protocol.json`.

## Client → server

### `input` (binary)

```
u8  type = 2
u32 ackTick      newest snapshot tick the client has decoded (0 = none): its delta baseline
u8  count        1-4 commands, oldest first
per command:
  u32 seq        >= 1 (as a signed 32-bit int), strictly increasing within the message
  u8  keys       bitmask, bits 0-4 only
  if keys has FIRE:
    f32 aim      radians, |aim| <= pi rounded up to float32
    u8  hasView  0 or 1
    f64 view     (if hasView) finite, >= 0
```

The message must be exactly this long (no trailing bytes) and at most 128 bytes. A walking
input with the 3 repeated commands is 26 bytes (the same in JSON was about 114).

`keys` bits: `1` = up, `2` = down, `4` = left, `8` = right, `16` = fire.

**One command = one tick.** The client sends one `input` message every 1/30 s. Its last
command is new (the keys held during that tick); the ones before it repeat the client's
previous 3 commands (**input redundancy**, like Valve's `cl_cmdbackup`), so a lost message is
covered by the next one. The server keeps only commands with a seq it hasn't seen yet, and
moves the player for exactly one fixed timestep (1/30 s) per command, so a client cannot claim
a longer duration to move faster.

The server queues commands per player and applies about one per tick (a jitter buffer, Stage
3): two per tick when more than 2 are waiting, at most 16 queued. A command whose `seq` is ≤ the
last one applied is ignored (duplicate, reordered or replayed). Gaps are allowed: a lost
command is never applied.

**Shooting (Stage 4).** A command with the fire bit fires a hitscan shot at angle `aim` from
the player's position *after* that command's movement, if the player is alive and their fire
cooldown is ready (6 commands since the last shot = 5 shots/s, counted in commands the server
applied). `aim` is a float32, and the client rounds its angle to float32 *before* using it, so
its predicted tracer and the server's shot use the identical angle. `view` is the fractional
server tick at which the client was drawing other players (its interpolation render time). The
server rewinds the other players to that moment before testing the hit (lag compensation). It
clamps `view` to at most 15 ticks (500 ms) behind its newest snapshot. Without `view`, the shot
is tested against present positions.

**Acks (Stage 5).** `ackTick` tells the server which snapshot the client holds, so the server
can delta-compress against it. The server ignores an ack for a tick it hasn't produced yet,
and acks never move backwards.

### JSON control messages

| `t`    | Fields                         | Rules (enforced by `ClientMessageParser`)                                    |
|--------|--------------------------------|-------------------------------------------------------------------------------|
| `join` | `name: string`, `room?: int`   | Name trimmed; 1–16 chars of `A-Z a-z 0-9 space _ -`. `room` 1–64; without it the server picks the first room with a free seat. Only once per connection. |
| `ping` | `c: number`                    | Finite number (the client's clock). Echoed back unchanged.                    |

### Limits

- Frames over 1024 bytes are rejected at the WebSocket layer; JSON messages over 512 chars are
  rejected before parsing; nesting depth ≤ 4. Binary inputs over 128 bytes are rejected.
- Rate limits per connection (token buckets): NEW input commands 32/s sustained, bursts up to
  16 (repeats are free, so redundancy can't be used to move faster); input messages separately
  32/s, bursts up to 16; `join` and `ping` share 5/s with bursts up to 5. Inputs over the limit
  are silently dropped.
- Each malformed or disallowed message gets an `error` reply. The 5th one closes the
  connection.
- A connection that sends nothing for 15 s is closed. The client pings every 500 ms.
- Rooms hold 32 players by default (`REWIND_ROOM_CAPACITY` overrides it, up to 1000; the load
  test uses 256). There are at most 64 rooms. A `join` that finds no seat gets `error: server
  full` (or `room full` if it asked for a room) and the connection closes.
- When the server shuts down (for example during a deploy) it closes every game connection with
  WebSocket close code **1012** ("Service Restart"). Clients reconnect automatically after any
  close, with exponential backoff (1 s, 2 s, 4 s, ... capped at 10 s, ±25% random), and join
  as a new player: a new session means a new player id, input seqs from 1 and new snapshot
  baselines.

## Server → client

### `snapshot` (binary)

A small per-client **header**, then a **body** that is shared by every client with the same
baseline:

```
header (13 bytes):
  u8  type = 1
  u32 tick          server tick of this snapshot
  u32 baselineTick  tick this is a delta against (0 = full snapshot)
  u32 ack           the last of THIS client's input seqs the server applied

body:
  u16 changedCount, then per player that differs from the baseline:
    u16 id
    u8  mask        1 = POS, 2 = HP, 4 = SCORE, 8 = NAME (a player new to the baseline: all four)
    [u16 x, u16 y]           if POS: position x 32
    [u8 hp]                  if HP
    [u16 kills, u16 deaths]  if SCORE
    [u8 len, len bytes]      if NAME: UTF-8 name
  u16 removedCount, then u16 id per player in the baseline who is gone
  u16 shotCount, then per shot resolved this tick:
    u16 shooter
    i32 seq                  the command that fired
    i16 x1, y1, x2, y2       tracer x 8 (signed: a miss can end outside the arena)
    u8  flags                1 = rewound, 2 = hit, 4 = kill
    [u16 rewind]             if rewound: how far the targets were rewound, in 0.1 ms
    [u16 victim, f64 hx, f64 hy, u16 nx, u16 ny]
                             if hit: victim id, the victim's rewound position (what the shooter
                             saw, full precision), and where it really was (x 32)
```

**Delta compression (Quake 3 style).** The baseline is the newest snapshot the client acked
that the server still has (it keeps 64 ticks, about 2 s). Without a usable ack, the client gets
a full snapshot, which is simply a delta against the empty state. Fields equal to the baseline
are left out, and so are whole players equal to it. Because the baseline is something the
client *acknowledged*, a lost or skipped snapshot never makes the next one undecodable. A client
that somehow lacks the baseline drops the snapshot and doesn't ack it; the server keeps sending
deltas against its last ack (or a full snapshot) until it catches up.

**Shots are events, not state.** A shot goes out only in the snapshot of the tick it was
resolved, whatever the baseline. If that snapshot is lost, so is the tracer; health, being
state, is correct again in the next snapshot.

- `hp` is health (0 = down; a player respawns 60 ticks = 2 s later at full health).
- `tick` increases by 1 every tick. Clients drop any snapshot whose `tick` is not newer than
  the last one they saw.
- Snapshots and stats may be dropped for a slow client (one whose outbound buffer is over
  64 KB). `welcome`, `pong` and `error` are always sent.

### JSON control messages

| `t`       | Fields                                                                                  | When                          |
|-----------|-----------------------------------------------------------------------------------------|-------------------------------|
| `welcome` | `id`, `room`, `tickRate`, `arenaWidth`, `arenaHeight`, `playerRadius`, `playerSpeed`, `maxHealth`, `fireCooldown`, `shotRange`, `respawnTicks`, `positionScale` | Once, in reply to `join` |
| `pong`    | `c` (copied from the ping)                                                               | In reply to `ping`            |
| `stats`   | `room`, `tickRate` (measured), `tickMsAvg`, `tickMsMax`, `players`, `bytesOut` (this room's snapshot bytes/s), `cpuPct` (server process, % of all cores), `inputsRateLimited`, `inputsStale` | Once a second, per room |
| `error`   | `msg`                                                                                   | After a rejected message      |

## HTTP

`GET /health` → `200 ok` (for hosting health checks). Any other non-WebSocket path → 404.
