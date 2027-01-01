package rip.antimatter.shaders;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LevelsTest {
    @Test
    void theLevelLiesInTheOptionFileAndNothingElseChanges() {
        assertEquals("medium", Levels.read(null), "no file: as the pack comes");
        assertEquals("medium", Levels.read("HAZE=1.25\n"));
        assertEquals("high", Levels.read("HAZE=1.25\r\nQUALITY=high\r\n"));
        assertEquals("medium", Levels.read("QUALITY=ultra\n"), "a file somebody has written in by hand");
        String high = Levels.with("HAZE=1.25\nQUALITY=low\nEXPOSURE=0.9\n", "high");
        assertEquals("HAZE=1.25\nEXPOSURE=0.9\nQUALITY=high\n", high);
        assertEquals("high", Levels.read(high));
        assertEquals("HAZE=1.25\nEXPOSURE=0.9\n", Levels.with(high, "medium"), "the standard is not written down, as on the option screen");
        assertEquals("QUALITY=low\n", Levels.with(null, "low"));
        assertEquals("", Levels.with(null, "medium"));
    }
}
