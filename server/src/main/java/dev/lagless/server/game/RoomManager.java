package dev.lagless.server.game;

import java.util.Map;
import java.util.TreeMap;

/**
 * Hands out seats in rooms. Called from Netty threads when a client joins, so the join is
 * accepted or refused immediately, without waiting for a game tick.
 *
 * <p>A client may ask for a specific room ("play with my friends in room 3"); otherwise it
 * goes into the lowest-numbered room with a free seat, and a new room opens when all are full.
 * Rooms are created on demand and kept (an empty room costs a few microseconds per tick).
 */
public final class RoomManager {
    /** Upper bound on rooms, so clients asking for "room 4000000" can't make us allocate. */
    public static final int MAX_ROOMS = 64;
    /** Players per room. The load test raises it (LAGLESS_ROOM_CAPACITY) to find the limit. */
    public static final int DEFAULT_CAPACITY = 32;
    /** Hard cap: player ids and counts are 16-bit on the wire, and 1000 is far past playable. */
    public static final int MAX_CAPACITY = 1000;

    private final GameLoopGroup group;
    private final ServerMetrics metrics;
    private final int capacity;
    private final Map<Integer, GameLoop> rooms = new TreeMap<>();

    public RoomManager(GameLoopGroup group, ServerMetrics metrics, int capacity) {
        if (capacity < 1 || capacity > MAX_CAPACITY) throw new IllegalArgumentException("room capacity 1-" + MAX_CAPACITY);
        this.group = group;
        this.metrics = metrics;
        this.capacity = capacity;
    }

    public int capacity() {
        return capacity;
    }

    /**
     * Reserves a seat. {@code requested} is a room id, or 0 for "any room".
     *
     * @return the room, with a seat reserved for the caller, or null if it (or every room) is full
     */
    public synchronized GameLoop reserveSeat(int requested) {
        if (requested < 0 || requested > MAX_ROOMS) return null;
        if (requested > 0) {
            GameLoop room = rooms.computeIfAbsent(requested, this::open);
            return room.tryReserveSeat() ? room : null;
        }
        for (GameLoop room : rooms.values()) if (room.tryReserveSeat()) return room;
        for (int id = 1; id <= MAX_ROOMS; id++) {
            if (!rooms.containsKey(id)) {
                GameLoop room = rooms.computeIfAbsent(id, this::open);
                return room.tryReserveSeat() ? room : null;
            }
        }
        return null;
    }

    public synchronized int roomCount() {
        return rooms.size();
    }

    private GameLoop open(int id) {
        GameLoop room = new GameLoop(id, capacity, metrics);
        group.register(room);
        return room;
    }
}
