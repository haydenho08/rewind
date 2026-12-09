# LagLess wire protocol

Transport: WebSocket at `/ws`, one JSON object per text frame. Every message has a type
field `t`. (Stage 5 replaces JSON with a binary encoding; the message set stays the same.)

Coordinates are world units: the arena is 1200 × 800, origin top-left, y grows downwards.

## Client → server

| `t`     | Fields                         | Rules (enforced by `ClientMessageParser`)                                  |
|---------|--------------------------------|-----------------------------------------------------------------------------|
| `join`  | `name: string`                 | Trimmed; 1–16 chars of `A-Z a-z 0-9 space _ -`. Only once per connection.   |
| `input` | `seq: int`, `keys: int`        | `seq` ≥ 1, a 32-bit integer; `keys` a bitmask using only bits 0–3. Only after `join`. |
| `ping`  | `c: number`                    | Finite number (the client's clock). Echoed back unchanged.                 |

`keys` bits: `1` = up, `2` = down, `4` = left, `8` = right.

**One input = one tick.** The client sends one `input` every 1/30 s with the keys held during
that tick. The server moves the player for exactly one fixed timestep (1/30 s) per input, so a
client cannot claim a longer duration to move faster.

`seq` must increase. The server ignores any input whose `seq` is ≤ the last one it applied
(duplicates, reordered or replayed messages). Gaps are allowed: a lost input is just never
applied.

### Limits

- Frames over 1024 bytes are rejected at the WebSocket layer; messages over 512 chars are
  rejected before JSON parsing; nesting depth ≤ 4.
- Rate limits per connection (token buckets): inputs 32/s sustained, bursts up to 16; `join`
  and `ping` share 5/s with bursts up to 5. Inputs over the limit are silently dropped.
- Each malformed or disallowed message gets an `error` reply. The 5th one closes the
  connection.
- A connection that sends nothing for 15 s is closed. The client pings every 500 ms.
- At most 32 players. A `join` beyond that gets `error: server full` and the connection closes.

## Server → client

| `t`        | Fields                                                                                  | When                         |
|------------|-----------------------------------------------------------------------------------------|------------------------------|
| `welcome`  | `id`, `tickRate`, `arenaWidth`, `arenaHeight`, `playerRadius`, `playerSpeed`             | Once, in reply to `join`      |
| `snapshot` | `tick`, `players: [{id, name, x, y, seq}]`                                               | Every tick (30/s)            |
| `pong`     | `c` (copied from the ping)                                                               | In reply to `ping`            |
| `stats`    | `tickRate` (measured), `tickMsAvg`, `tickMsMax`, `players`                              | Once a second                |
| `error`    | `msg`                                                                                   | After a rejected message      |

- `snapshot.players[i].seq` is the last input sequence number the server applied for that
  player. Stage 2 uses it for server reconciliation.
- `tick` increases by 1 every tick. Clients drop any snapshot whose `tick` is not newer than
  the last one they saw.
- Snapshots and stats may be dropped for a slow client (one whose outbound buffer is over
  64 KB). `welcome`, `pong` and `error` are always sent.

## HTTP

`GET /health` → `200 ok` (for hosting health checks). Any other non-WebSocket path → 404.
