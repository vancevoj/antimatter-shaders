package rip.antimatter.shaders;

import rip.antimatter.api.PackLevels;
import rip.antimatter.early.Goal;

/** The lock at the quality of our two packs while Antimatter's Best Graphics is on: open, and it chooses the level; closed, and the level stays. With a core from before the locks there is none. */
public final class PackLock {
    /** The option it belongs to. */
    private static final String QUALITY = "QUALITY";

    private PackLock() {
    }

    public static boolean there(String pack, String option) {
        try {
            return option.equals(QUALITY) && Levels.has(pack) && PackLevels.locks() != null && PackLevels.locks().there();
        } catch (LinkageError olderCore) {
            return false;
        }
    }

    public static boolean shut(String pack) {
        return PackLevels.locks().locked(pack);
    }

    public static void set(String pack, boolean on) {
        PackLevels.locks().lock(pack, on);
    }

    /** The level in the text of an option file. */
    public static String level(String options) {
        return Levels.read(options);
    }

    public static String help(boolean shut) {
        return shut ? Goal.SHUT_HELP : Goal.OPEN_HELP;
    }
}
