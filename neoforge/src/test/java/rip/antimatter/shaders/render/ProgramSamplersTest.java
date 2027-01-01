package rip.antimatter.shaders.render;

import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ProgramSamplersTest {
    private static Map<String, int[]> linked(int a, int b) {
        return Map.of("depth", new int[]{a, 0}, "noise", new int[]{b, 0});
    }

    @Test
    void newFramesReassignUnitsWithoutLookingUpTheirLocations() {
        var state = new Pipeline.ProgState(1);
        String[] names = {"noise", "depth"};
        state.refresh(1, 5, false);
        int[] expected = {9, 2};
        assertArrayEquals(expected, state.locations(names, linked(2, 9)));
        for (int frame = 2; frame <= 300; frame++) {
            state.unitsSet = true;
            state.refresh(frame, 5, false);
            assertFalse(state.unitsSet);
            assertArrayEquals(expected, state.locations(names, null)); // no GL context
        }
        state.refresh(300, 6, false);
        assertArrayEquals(new int[]{7, 4}, state.locations(names, linked(4, 7)));
        state.refresh(300, 6, true);
        assertArrayEquals(new int[]{1, 0}, state.locations(names, linked(0, 1)));
    }

    @Test
    void onlySkipReadbackWhenDoingAFullUploadAnyway() {
        var state = new Pipeline.ProgState(1);
        assertTrue(state.checked(true));
        assertTrue(state.checked(true));
        assertFalse(state.needsUpload()); // no sentinel, resets the streak
        for (int i = 0; i < 3; i++) assertTrue(state.checked(true));
        for (int i = 0; i < 63; i++) {
            state.unitsSet = true;
            state.planFrame = 2;
            boolean upload = state.needsUpload();
            assertTrue(upload);
            state.refresh(2, 7, upload);
            assertFalse(state.unitsSet);
            assertEquals(-1, state.planFrame);
        }
        assertFalse(state.needsUpload()); // probes again
        assertTrue(state.checked(true));
        assertFalse(state.needsUpload());
    }

    @Test
    void variantsAndSamplerOrderAreIndependent() {
        var base = new Pipeline.ProgState(1);
        var variant = new Pipeline.ProgState(2);
        String[] names = {"noise", "depth"};
        base.locations(names, linked(7, 2));
        variant.locations(names, linked(1, 5));
        assertArrayEquals(new int[]{2, 7}, base.locations(names, null));
        assertArrayEquals(new int[]{5, 1}, variant.locations(names, null));
        assertArrayEquals(new int[]{1, 5}, variant.locations(new String[]{"depth", "noise"}, linked(1, 5)));
    }
}
