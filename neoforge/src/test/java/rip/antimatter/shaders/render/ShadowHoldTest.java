package rip.antimatter.shaders.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ShadowHoldTest {
    @Test void staticPlayerShadowBoundedByAgeTicksAndTerrain() {
        assertTrue(Shadow.stillCurrent(8_999_999L, 9, 9, 101, 101));
        assertFalse(Shadow.stillCurrent(9_000_000L, 9, 9, 101, 101));
        assertFalse(Shadow.stillCurrent(-1, 9, 9, 101, 101));
        assertTrue(Shadow.stillCurrent(11_999_999, 10, 9, 101, 101));
        assertFalse(Shadow.stillCurrent(12_000_000, 10, 9, 101, 101));
        assertFalse(Shadow.stillCurrent(10, 11, 9, 101, 101));
        assertFalse(Shadow.stillCurrent(10, 8, 9, 101, 101));
        assertFalse(Shadow.stillCurrent(10, 9, 9, 102, 101));
    }

    @Test void scheduledRefreshCanWaitOnlyForTheFirstFrameAfterATick() {
        assertTrue(Shadow.afterTick(1, 2, 50_000_000, 5_000_000));
        assertFalse(Shadow.afterTick(0, 2, 50_000_000, 5_000_000));
        assertFalse(Shadow.afterTick(2, 2, 50_000_000, 5_000_000));
        assertFalse(Shadow.afterTick(1, 3, 50_000_000, 5_000_000));
        assertFalse(Shadow.afterTick(1, 2, 50_000_000, 0));
        assertFalse(Shadow.afterTick(1, 2, 50_000_000, 9_000_000));
        assertFalse(Shadow.afterTick(1, 2, 20_000_000, 5_000_000));
    }

    @Test void oneExtraTickOnly() {
        assertTrue(Shadow.canHold(1, 40_000_000, 2048, 0f, false, false, false));
        assertFalse(Shadow.canHold(2, 45_000_000, 2048, 0f, false, true, false));
        assertFalse(Shadow.canHold(1, 55_000_000, 2048, 0f, false, true, false));
        assertFalse(Shadow.canHold(-1, 0, 2048, 0f, false, true, false));
        assertFalse(Shadow.canHold(1, -1, 2048, 0f, false, true, false));
    }

    @Test void lightMovementRequiresMatchingMatricesAndASubTexelShift() {
        float delta = 1f / 24000f;
        assertTrue(Shadow.canHold(1, 0, 2048, delta, true, true, false));
        assertTrue(Shadow.canHold(1, 0, 2048, -delta, true, true, false));
        assertFalse(Shadow.canHold(1, 0, 4096, delta, true, true, false));
        assertFalse(Shadow.canHold(1, 0, 2048, delta, true, false, false));
        assertFalse(Shadow.canHold(1, 0, 2048, 0f, true, true, true));
        assertFalse(Shadow.canHold(1, 0, 2048, Float.NaN, true, true, false));
    }

    @Test void onlyUnchangedClearLightWithPinnedMatricesCanWaitAgain() {
        assertTrue(Shadow.canHold(2, 90_000_000, 2048, 0, false, true, false, true));
        assertFalse(Shadow.canHold(3, 90_000_000, 2048, 0, false, true, false, true));
        assertFalse(Shadow.canHold(2, 105_000_000, 2048, 0, false, true, false, true));
        assertFalse(Shadow.canHold(2, 90_000_000, 2048, 0, true, true, false, true));
        assertFalse(Shadow.canHold(2, 90_000_000, 2048, 0, false, false, false, true));
        assertFalse(Shadow.canHold(2, 90_000_000, 2048, .01f, false, true, false, true));
        assertTrue(Shadow.afterTick(1, 3, 50_000_000, 5_000_000, true));
        assertFalse(Shadow.afterTick(1, 4, 50_000_000, 5_000_000, true));
    }
}
