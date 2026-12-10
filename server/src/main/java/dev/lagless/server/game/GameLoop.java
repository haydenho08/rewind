package dev.lagless.server.game;

import dev.lagless.server.net.Session;
import dev.lagless.server.protocol.ServerMessages;
import dev.lagless.server.protocol.SnapshotCodec;
import dev.lagless.server.protocol.SnapshotHistory;
import dev.lagless.server.protocol.SnapshotState;
import dev.lagless.sim.Hitscan;
import dev.lagless.sim.InputCmd;
import dev.lagless.sim.PlayerState;
import dev.lagless.sim.SimConfig;
import dev.lagless.sim.World;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One room's authoritative game loop: its World, players, input buffers and snapshot history.
 * Ticked by ONE thread of a {@link GameLoopGroup} (the same thread for the room's whole life),
 * which is the only thread that ever touches this room's game state.
 *
 * <p>Threading model:
 * <ul>
 *   <li>Netty event-loop threads parse/validate messages and call {@link #submit}, which only
 *       appends to a lock-free {@link ConcurrentLinkedQueue}. They never touch the World.
 *   <li>This thread, at the start of every tick, drains that queue, applies the events, steps
 *       the World, then hands encoded snapshots back to Netty via {@link Session#send}, which
 *       never blocks.
 * </ul>
 * Because only this thread reads or writes the World, the simulation needs no locks at all.
 */
public final class GameLoop {
    private static final Logger log = LoggerFactory.getLogger(GameLoop.class);

    public static final long TICK_NANOS = 1_000_000_000L / SimConfig.TICK_RATE;
    public static final int MAX_PLAYERS = RoomManager.DEFAULT_CAPACITY;
    /** Player ids are 16-bit on the wire; they wrap around, skipping ids still in use. */
    static final int MAX_PLAYER_ID = 65_535;

    private final int roomId;
    private final int capacity;
    /**
     * Seats reserved by {@link RoomManager} on Netty threads (atomic: several may join at once).
     * A seat is given back on THIS thread when the player is removed, so the World never holds
     * more than {@code capacity} players, even when a join races a leave.
     */
    private final AtomicInteger seats = new AtomicInteger();

    private final Queue<GameEvent> inbox = new ConcurrentLinkedQueue<>();
    private final ServerMetrics metrics;

    // ---- Everything below is owned by the game-loop thread only. ----
    private final World world = new World();
    private final Map<Session, Integer> playerBySession = new HashMap<>();
    /** One jitter buffer per player id (TreeMap: apply inputs in deterministic player order). */
    private final Map<Integer, InputBuffer> inputBuffers = new TreeMap<>();
    private int nextPlayerId = 1;
    /** The snapshot states we sent over the last ~2 s: delta baselines (Stage 5) and lag compensation (Stage 4). */
    private final SnapshotHistory history = new SnapshotHistory();
    private final LagCompensator lagCompensator = new LagCompensator(history);
    /** Per client: the newest snapshot tick it has acked, i.e. the baseline we may delta against. */
    private final Map<Session, Long> ackedTick = new HashMap<>();
    /** Bytes of snapshots queued for sending this stats window (bandwidth measurement). */
    private long snapshotBytes;
    /** Shots resolved during the current tick, sent with this tick's snapshot. */
    private final List<ShotEvent> shotsThisTick = new ArrayList<>();

    private long statsWindowStart;
    private int ticksInWindow;
    private long tickNanosSum;
    private long tickNanosMax;

    public GameLoop(int roomId, int capacity, ServerMetrics metrics) {
        this.roomId = roomId;
        this.capacity = capacity;
        this.metrics = metrics;
        this.statsWindowStart = System.nanoTime();
    }

    /** A single room of default size, for tests. */
    public GameLoop(ServerMetrics metrics) {
        this(1, MAX_PLAYERS, metrics);
    }

    public int roomId() {
        return roomId;
    }

    /** Called from Netty threads (via RoomManager). Lock-free. */
    boolean tryReserveSeat() {
        return seats.getAndUpdate(n -> n < capacity ? n + 1 : n) < capacity;
    }

    private void releaseSeat(Session s) {
        if (s.room() == this) seats.decrementAndGet(); // only seats RoomManager reserved
    }

    /** Called from Netty threads. Lock-free and non-blocking. */
    public void submit(GameEvent event) {
        inbox.add(event);
    }

    /**
     * Runs one tick and records how long it took. Called by this room's GameLoopGroup thread.
     * The timed span covers EVERYTHING the room does per tick, stats included, so nothing slow
     * can hide outside the measurement (see ServerMetrics.processCpuPercent for why).
     */
    void runTick() {
        long start = System.nanoTime();
        publishStatsIfDue(start);
        tick();
        long tickNanos = System.nanoTime() - start;
        ticksInWindow++;
        tickNanosSum += tickNanos;
        tickNanosMax = Math.max(tickNanosMax, tickNanos);
    }

    /** One simulation step. Package-private so tests can drive the loop without a thread. */
    void tick() {
        drainInbox();
        applyBufferedInputs();
        world.advanceTick();
        SnapshotState state = SnapshotState.capture(world);
        history.record(state);
        broadcastSnapshot(state);
        shotsThisTick.clear();
    }

    /**
     * Each player consumes ~one input per tick from their jitter buffer (see InputBuffer).
     * Shots are resolved right as their command is applied, in player-id order, so if two
     * players shoot each other in the same tick the lower id's shot lands first: a fixed,
     * deterministic tie-break.
     */
    private void applyBufferedInputs() {
        for (Map.Entry<Integer, InputBuffer> e : inputBuffers.entrySet()) {
            for (InputCmd cmd : e.getValue().takeForTick()) {
                switch (world.applyInput(e.getKey(), cmd)) {
                    case IGNORED -> metrics.inputsStale.increment();
                    case FIRED -> resolveShot(e.getKey(), cmd);
                    case APPLIED -> { }
                }
            }
        }
    }

    /**
     * Hitscan with lag compensation. The shooter fires from their present position; the
     * targets are put back where the shooter's screen showed them (see LagCompensator).
     */
    private void resolveShot(int shooterId, InputCmd cmd) {
        PlayerState shooter = world.player(shooterId);
        long latest = world.tick(); // newest snapshot the client could have seen
        List<Hitscan.Target> targets = null;
        double rewindMs = Double.NaN;
        if (cmd.hasViewTick()) {
            double view = LagCompensator.clampViewTick(cmd.viewTick(), latest);
            targets = lagCompensator.targetsAt(view);
            if (targets != null) rewindMs = (latest - view) * 1000.0 / SimConfig.TICK_RATE;
        }
        if (targets == null) targets = presentTargets(); // no view tick: no compensation
        // Whoever was hit must still be in the game and alive NOW: a shot can't hurt a player
        // who already left or went down this tick (it flies on to whoever is behind them).
        targets.removeIf(t -> {
            PlayerState now = world.player(t.id());
            return now == null || !now.alive();
        });

        Hitscan.Hit hit = Hitscan.trace(shooter.x(), shooter.y(), cmd.aim(), SimConfig.SHOT_RANGE, shooterId, targets);
        double dist = hit == null ? SimConfig.SHOT_RANGE : hit.distance();
        double x2 = shooter.x() + Math.cos(cmd.aim()) * dist;
        double y2 = shooter.y() + Math.sin(cmd.aim()) * dist;
        if (hit == null) {
            shotsThisTick.add(new ShotEvent(latest + 1, shooterId, cmd.seq(), shooter.x(), shooter.y(), x2, y2,
                    0, false, rewindMs, 0, 0, 0, 0));
            return;
        }
        Hitscan.Target seen = targets.stream().filter(t -> t.id() == hit.targetId()).findFirst().orElseThrow();
        PlayerState victim = world.player(hit.targetId());
        boolean kill = world.applyHit(shooterId, victim.id());
        shotsThisTick.add(new ShotEvent(latest + 1, shooterId, cmd.seq(), shooter.x(), shooter.y(), x2, y2,
                victim.id(), kill, rewindMs, seen.x(), seen.y(), victim.x(), victim.y()));
        // debug, not info: console output is I/O on the game thread, and kills are frequent under load.
        if (kill) log.debug("Room {}: player {} eliminated player {}", roomId, shooterId, victim.id());
    }

    private List<Hitscan.Target> presentTargets() {
        List<Hitscan.Target> out = new ArrayList<>();
        for (PlayerState p : world.players()) if (p.alive()) out.add(new Hitscan.Target(p.id(), p.x(), p.y()));
        return out;
    }

    private void drainInbox() {
        GameEvent e;
        while ((e = inbox.poll()) != null) {
            switch (e) {
                case GameEvent.Join j -> handleJoin(j);
                case GameEvent.Input in -> handleInput(in);
                case GameEvent.Leave l -> handleLeave(l);
                case GameEvent.Ack a -> handleAck(a);
            }
        }
    }

    private void handleJoin(GameEvent.Join j) {
        if (playerBySession.containsKey(j.session())) return; // already joined
        if (playerBySession.size() >= capacity) { // defence in depth: RoomManager already checked
            releaseSeat(j.session());
            j.session().send(ServerMessages.error("room full"), false);
            j.session().close();
            return;
        }
        int id = allocatePlayerId();
        world.addPlayer(id, j.name());
        playerBySession.put(j.session(), id);
        inputBuffers.put(id, new InputBuffer());
        j.session().send(ServerMessages.welcome(id, roomId), false);
        log.info("Room {}: player {} '{}' joined from {} ({} online)", roomId, id, j.name(), j.session(), playerBySession.size());
    }

    /** Next id, wrapping within 16 bits and skipping ids in use (needs 65k joins to wrap at all). */
    private int allocatePlayerId() {
        while (true) {
            int id = nextPlayerId;
            nextPlayerId = nextPlayerId % MAX_PLAYER_ID + 1;
            if (world.player(id) == null) return id;
        }
    }

    private void handleInput(GameEvent.Input in) {
        Integer id = playerBySession.get(in.session());
        if (id == null) return; // input before join, or after leave: ignore
        // Stage 3: queue it; applyBufferedInputs() consumes it at a steady pace.
        int lastApplied = world.player(id).lastProcessedSeq();
        if (!inputBuffers.get(id).offer(in.cmd(), lastApplied)) metrics.inputsStale.increment();
    }

    private void handleLeave(GameEvent.Leave l) {
        Integer id = playerBySession.remove(l.session());
        ackedTick.remove(l.session());
        if (id != null) {
            world.removePlayer(id);
            inputBuffers.remove(id);
            releaseSeat(l.session());
            log.info("Room {}: player {} left ({} online)", roomId, id, playerBySession.size());
        }
    }

    /**
     * Acks only move forward, and only to ticks we actually produced: a client can't make us
     * delta against a state we don't have (it would just get a full snapshot).
     */
    private void handleAck(GameEvent.Ack a) {
        if (!playerBySession.containsKey(a.session()) || a.tick() > world.tick()) return;
        ackedTick.merge(a.session(), a.tick(), Math::max);
    }

    /**
     * Delta snapshots (Stage 5). Each client gets "what changed since the tick you acked". The
     * body depends only on that baseline, so clients that acked the same tick share one
     * encoding; usually everyone with a similar ping acked the same recent tick, so this is a
     * handful of encodings per tick rather than one per player. Only the 13-byte header (which
     * carries that client's own input ack) is per client.
     */
    private void broadcastSnapshot(SnapshotState state) {
        if (playerBySession.isEmpty()) return;
        Map<Long, byte[]> bodies = new HashMap<>();
        for (Map.Entry<Session, Integer> e : playerBySession.entrySet()) {
            Session s = e.getKey();
            Long acked = ackedTick.get(s);
            SnapshotState base = acked == null ? null : history.get(acked); // null: too old, or none yet
            long baseTick = base == null ? 0 : base.tick();
            byte[] body = bodies.computeIfAbsent(baseTick, t -> SnapshotCodec.body(state, base, shotsThisTick));
            byte[] header = SnapshotCodec.header(state.tick(), baseTick, world.player(e.getValue()).lastProcessedSeq());
            if (s.sendBinary(header, body, true)) {
                snapshotBytes += header.length + body.length;
            } else {
                metrics.snapshotsDropped.increment();
            }
        }
    }

    /** Once a second: tick rate, tick times and bandwidth for the last window, to every player. */
    private void publishStatsIfDue(long now) {
        long windowNanos = now - statsWindowStart;
        if (windowNanos >= 1_000_000_000L) {
            if (!playerBySession.isEmpty() && ticksInWindow > 0) {
                double tickRate = ticksInWindow * 1e9 / windowNanos;
                byte[] stats = ServerMessages.stats(roomId, tickRate, tickNanosSum / 1e6 / ticksInWindow,
                        tickNanosMax / 1e6, playerBySession.size(), snapshotBytes * 1e9 / windowNanos,
                        ServerMetrics.processCpuPercent(), metrics.inputsRateLimited.sum(), metrics.inputsStale.sum());
                for (Session s : playerBySession.keySet()) s.send(stats, true);
            }
            statsWindowStart = now;
            snapshotBytes = 0;
            ticksInWindow = 0;
            tickNanosSum = 0;
            tickNanosMax = 0;
        }
    }

    // ---- Test hooks (read on the game thread / in single-threaded tests only) ----
    World worldForTest() {
        return world;
    }
}
