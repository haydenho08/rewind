package dev.lagless.server.game;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class RoomManagerTest {
    private final RoomManager rooms = new RoomManager(new GameLoopGroup(2), new ServerMetrics(), 3);

    @Test
    void fillsTheLowestRoomFirstThenOpensAnother() {
        GameLoop first = rooms.reserveSeat(0);
        assertSame(first, rooms.reserveSeat(0));
        assertSame(first, rooms.reserveSeat(0));
        GameLoop second = rooms.reserveSeat(0);
        assertEquals(1, first.roomId());
        assertEquals(2, second.roomId());
    }

    @Test
    void aRequestedRoomIsOpenedOnDemandAndCanFillUp() {
        for (int i = 0; i < 3; i++) assertEquals(7, rooms.reserveSeat(7).roomId());
        assertNull(rooms.reserveSeat(7), "room 7 is full");
        assertEquals(1, rooms.reserveSeat(0).roomId(), "'anywhere' still finds room 1");
    }

    @Test
    void roomIdsAreBounded() {
        assertNull(rooms.reserveSeat(RoomManager.MAX_ROOMS + 1));
        assertNull(rooms.reserveSeat(-1));
        for (int i = 0; i < RoomManager.MAX_ROOMS * 3; i++) rooms.reserveSeat(0);
        assertNull(rooms.reserveSeat(0), "every room full: server full");
        assertEquals(RoomManager.MAX_ROOMS, rooms.roomCount());
    }

    @Test
    void concurrentJoinsNeverOverfillARoom() throws Exception {
        // 64 threads race for seats; each room must end up with exactly its capacity.
        Map seatsPerRoom = new Map();
        CountDownLatch go = new CountDownLatch(1);
        Thread[] ts = new Thread[64];
        for (int i = 0; i < ts.length; i++) {
            ts[i] = new Thread(() -> {
                try {
                    go.await();
                } catch (InterruptedException e) {
                    return;
                }
                GameLoop r = rooms.reserveSeat(0);
                if (r != null) seatsPerRoom.add(r.roomId());
            });
            ts[i].start();
        }
        go.countDown();
        for (Thread t : ts) t.join();
        Set<Integer> notFull = new HashSet<>();
        seatsPerRoom.counts.forEach((room, n) -> {
            if (n.get() > 3) throw new AssertionError("room " + room + " has " + n + " seats");
            if (n.get() < 3) notFull.add(room);
        });
        assertEquals(1, notFull.size(), "64 = 21 full rooms of 3 + 1 seat in the last");
    }

    private static final class Map {
        final ConcurrentHashMap<Integer, AtomicInteger> counts = new ConcurrentHashMap<>();

        void add(int room) {
            counts.computeIfAbsent(room, k -> new AtomicInteger()).incrementAndGet();
        }
    }
}
