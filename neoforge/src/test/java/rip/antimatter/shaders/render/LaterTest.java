package rip.antimatter.shaders.render;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The order and the limits of what is made beside the game, without a pack and without a driver. */
class LaterTest {
    private static final class Fake implements Later.Maker {
        final Set<Integer> there = ConcurrentHashMap.newKeySet();
        final List<Integer> texts = Collections.synchronizedList(new ArrayList<>());
        final List<Integer> made = new ArrayList<>();
        final Set<Integer> missing = Set.of(Roles.GLINT), noRoom = Set.of(Roles.WEATHER), strange = Set.of(Roles.HAND_WATER);
        boolean ahead = true, running = true, over;
        int started;
        Thread textThread;

        @Override
        public boolean settled(int role) {
            return there.contains(role);
        }

        @Override
        public boolean ahead() {
            return ahead;
        }

        @Override
        public boolean text(int role) {
            textThread = Thread.currentThread();
            if (role == Roles.BEACON) throw new IllegalStateException("a program that cannot be read");
            if (missing.contains(role)) return false;
            texts.add(role);
            return true;
        }

        @Override
        public boolean startNext() {
            if (started >= texts.size()) return false;
            started++;
            return true;
        }

        @Override
        public boolean linking() {
            return running;
        }

        @Override
        public boolean room(int role) {
            return !noRoom.contains(role);
        }

        @Override
        public void make(int role) {
            there.add(role);
            made.add(role);
        }

        @Override
        public boolean alike(int role, int other) {
            return there.contains(other) && !strange.contains(role);
        }

        @Override
        public void over() {
            over = true;
        }
    }

    private static void untilStarted(Later l, Fake f, int texts) throws InterruptedException {
        for (int i = 0; i < 2000 && (f.texts.size() < texts || f.started < texts); i++) {
            l.step(System.nanoTime() + 1_000_000);
            Thread.sleep(1);
        }
        assertEquals(texts, f.started);
    }

    @Test
    void everythingInItsTime() throws Exception {
        Fake f = new Fake();
        f.there.addAll(List.of(Roles.ENTITIES, Roles.HAND, Roles.PARTICLES, Roles.EYES));
        Later l = new Later(f, System.nanoTime());
        for (int i = 1; i < Later.AFTER; i++) assertFalse(l.step(System.nanoTime() + 1_000_000));
        assertTrue(f.texts.isEmpty());
        assertEquals(-1, l.standIn(Roles.ENTITIES_TRANSLUCENT, System.nanoTime()), "nothing is on its way yet: it is made at once");
        untilStarted(l, f, Later.ROLES.length - 3); // eyes were there, glint has none, the beacon cannot be read
        assertNotEquals(Thread.currentThread(), f.textThread);
        assertFalse(f.texts.contains(Roles.EYES), "was there already");

        assertFalse(l.step(System.nanoTime() + 1_000_000));
        assertTrue(f.made.isEmpty(), "the driver is still at work");
        assertEquals(Roles.ENTITIES, l.standIn(Roles.ENTITIES_TRANSLUCENT, System.nanoTime()));
        assertEquals(Roles.PARTICLES, l.standIn(Roles.WEATHER, System.nanoTime()));
        assertEquals(-1, l.standIn(Roles.HAND_WATER, System.nanoTime()), "writes other buffers");
        assertEquals(-1, l.standIn(Roles.BLOCK_TRANSLUCENT, System.nanoTime()), "its relative is not there");
        assertEquals(-1, l.standIn(Roles.LIGHTNING, System.nanoTime()), "has no relative");
        assertEquals(-1, l.standIn(Roles.ENTITIES_TRANSLUCENT, System.nanoTime() + Later.LONGEST_NS + 1), "not for ever");

        f.running = false;
        int before = 0, steps = 0;
        while (!l.step(System.nanoTime() + 1_000_000)) {
            assertTrue(f.made.size() <= before + 1, "one a picture");
            before = f.made.size();
            assertTrue(++steps < 200);
            assertEquals(-1, l.standIn(Roles.ENTITIES_TRANSLUCENT, System.nanoTime()), "it is finished: made in a moment");
        }
        assertTrue(f.over);
        assertEquals(Later.ROLES.length - 4, f.made.size()); // rain needs a buffer that is not there yet
        for (int r : List.of(Roles.GLINT, Roles.WEATHER, Roles.BEACON)) assertFalse(f.made.contains(r));
    }

    @Test
    void nothingWhereNothingCanBeStarted() {
        Fake f = new Fake();
        f.ahead = false;
        Later l = new Later(f, System.nanoTime());
        for (int i = 1; i < Later.AFTER; i++) assertFalse(l.step(0));
        assertTrue(l.step(0));
        assertTrue(f.over && f.texts.isEmpty() && f.made.isEmpty());
    }

    @Test
    void aPackThatGoesStopsIt() {
        Fake f = new Fake();
        Later l = new Later(f, System.nanoTime());
        for (int i = 0; i < Later.AFTER; i++) l.step(0);
        l.stop();
        int started = f.started;
        assertTrue(l.step(System.nanoTime() + 1_000_000));
        assertEquals(started, f.started);
        assertEquals(-1, l.standIn(Roles.ENTITIES_TRANSLUCENT, System.nanoTime()));
        assertTrue(f.made.isEmpty());
    }

    @Test
    void relativesHaveTheSameVertices() {
        for (int r = 0; r < Roles.COUNT; r++) {
            int o = Later.relative(r);
            if (o < 0) continue;
            assertEquals(Roles.ALL[r].format(), Roles.ALL[o].format(), Roles.ALL[r].name());
            assertEquals(Roles.shadow(r), Roles.shadow(o), Roles.ALL[r].name());
            assertFalse(Roles.ALL[r].terrain() || Roles.ALL[o].terrain());
        }
        assertEquals(Later.ROLES.length, Arrays.stream(Later.ROLES).distinct().count());
    }
}
