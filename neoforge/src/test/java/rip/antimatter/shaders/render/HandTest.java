package rip.antimatter.shaders.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which of the two hand passes draws what, also when another mod holds the hand back until after the world (#36). */
class HandTest {
    @Test
    void eachPassDrawsItsOwnKind() {
        assertFalse(Hand.leavesOut(Hand.OPAQUE, Draw.HAND));
        assertTrue(Hand.leavesOut(Hand.OPAQUE, Draw.HAND_TRANSLUCENT));
        assertTrue(Hand.leavesOut(Hand.TRANSLUCENT, Draw.HAND));
        assertFalse(Hand.leavesOut(Hand.TRANSLUCENT, Draw.HAND_TRANSLUCENT));
        for (int kind : new int[]{Draw.HAND, Draw.HAND_TRANSLUCENT}) {
            assertFalse(Hand.leavesOut(Hand.NONE, kind));
            assertFalse(Hand.leavesOut(Hand.ALL, kind));
        }
    }

    @Test
    void aHandHeldBackIsDrawnLater() {
        Hand.begin();
        assertEquals(Hand.ALL, Hand.later());
        Hand.drawn();
        assertEquals(Hand.TRANSLUCENT, Hand.later());
        Hand.begin();
        assertEquals(Hand.ALL, Hand.later());
    }
}
