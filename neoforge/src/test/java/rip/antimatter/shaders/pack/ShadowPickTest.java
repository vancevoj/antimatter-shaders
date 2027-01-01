package rip.antimatter.shaders.pack;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShadowPickTest {
    private final ShadowPick<String> pick = new ShadowPick<>(3, 32, 0.012f);
    private long now = 1;

    private void round(Object... nameKeyDistanceSize) {
        now += 50_000_000L;
        assertTrue(pick.begin(now));
        for (int i = 0; i < nameKeyDistanceSize.length; i += 3) {
            String n = (String) nameKeyDistanceSize[i];
            double d = ((Number) nameKeyDistanceSize[i + 1]).doubleValue();
            pick.offer(n, n.hashCode(), d * d, ((Number) nameKeyDistanceSize[i + 2]).doubleValue(), n.equals("me"));
        }
        pick.end();
    }

    private boolean has(String n) {
        return pick.has(n.hashCode());
    }

    @Test
    void largestFirst() {
        round("rabbit", 10, 0.5, "cow", 10, 1.4, "far cow", 30, 1.4, "near rabbit", 3, 0.5, "me", 0, 1.8);
        assertEquals(3, pick.things().size());
        assertTrue(has("me") && has("near rabbit") && has("cow"));
        assertFalse(has("rabbit") || has("far cow"));
    }

    @Test
    void nothingTooFarOrTooSmall() {
        round("cow", 33, 1.4, "item", 25, 0.25, "rabbit", 31, 0.5);
        assertEquals(List.of("rabbit"), pick.things());
    }

    @Test
    void thePlayerAlways() {
        round("me", 200, 1.8, "a", 1, 2, "b", 1, 2, "c", 1, 2);
        assertTrue(has("me"));
        assertEquals(3, pick.things().size());
    }

    @Test
    void doesNotComeAndGoAtTheLimit() {
        round("a", 10, 1, "b", 10, 1, "c", 10, 1);
        round("a", 10, 1, "b", 10, 1, "c", 10, 1, "d", 9.5, 1);
        assertFalse(has("d"), "hardly nearer than those that cast already");
        round("a", 10, 1, "b", 10, 1, "c", 10, 1, "d", 5, 1);
        assertTrue(has("d"));
        round("a", 31.9, 1);
        round("a", 33, 1);
        assertTrue(has("a"), "a step over the edge");
        round("a", 35, 1);
        assertFalse(has("a"));
    }

    @Test
    void someTimesASecond() {
        round("a", 1, 1);
        assertFalse(pick.begin(now + 1_000_000));
        assertTrue(has("a"));
        round();
        assertTrue(pick.things().isEmpty());
        assertFalse(has("a"));
    }

    @Test
    void manyAlike() {
        now += 50_000_000L;
        assertTrue(pick.begin(now));
        for (int i = 0; i < 5000; i++) pick.offer("m" + i, i, 100, 1, false);
        pick.end();
        assertEquals(3, pick.things().size());
    }
}
