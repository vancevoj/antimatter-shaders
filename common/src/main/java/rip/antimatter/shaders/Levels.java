package rip.antimatter.shaders;

import rip.antimatter.shaders.pack.BuiltIn;
import rip.antimatter.api.PackLevels;

import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The quality of the two packs of the add-on, asked for and set by Antimatter's Best Graphics. It lies in the pack's option file like a choice of the
 * player, so everything else reads it from where it always was.
 */
public final class Levels {
    private static final String KEY = "QUALITY=";
    private static final List<String> ALL = List.of("low", "medium", "high");
    private static final String STANDARD = "medium";
    /** By pack, as the files say it: asked in every tick. */
    private static final Map<String, String> KNOWN = new HashMap<>();

    /** A preset sets it right now, not the option screen. */
    static boolean choosing;

    private Levels() {
    }

    /** With a core from before the levels nothing happens. */
    static void register() {
        try {
            Answers.register();
        } catch (LinkageError olderCore) {
            // it does not ask for them, and has no such interface
        }
    }

    /** Best Graphics changes something now, not the player. */
    static boolean byItself() {
        try {
            return PackLevels.byItself();
        } catch (LinkageError olderCore) {
            return false;
        }
    }

    /** The options of this pack were written. */
    static void written(String pack) {
        KNOWN.remove(pack);
    }

    private static String of(String pack) {
        return KNOWN.computeIfAbsent(pack, p -> read(Shaders.readOptions(p)));
    }

    static String read(String options) {
        if (options != null) for (String line : options.split("\\R")) {
            String l = line.strip();
            if (l.startsWith(KEY) && ALL.contains(l.substring(KEY.length()).strip())) return l.substring(KEY.length()).strip();
        }
        return STANDARD;
    }

    /** The options with another level. The standard one is not written down, as on the option screen. */
    static String with(String options, String level) {
        StringBuilder out = new StringBuilder();
        if (options != null) for (String line : options.split("\\R")) if (!line.isBlank() && !line.strip().startsWith(KEY)) out.append(line).append('\n');
        if (!level.equals(STANDARD)) out.append(KEY).append(level).append('\n');
        return out.toString();
    }

    private static boolean has(String pack) {
        return pack != null && BuiltIn.is(pack) && BuiltIn.ours(Shaders.packsDir(), pack);
    }

    /** A class of its own: with a core from before the levels it cannot be loaded, and nothing else here may depend on that. */
    private static final class Answers implements PackLevels.Source {
        static void register() {
            PackLevels.register(new Answers());
        }

        @Override
        public Map<String, String> chosen() {
            Map<String, String> out = new LinkedHashMap<>();
            for (String p : BuiltIn.with(List.of())) if (has(p)) out.put(p, of(p));
            return out;
        }

        @Override
        public List<String> levels(String pack) {
            return has(pack) ? ALL : List.of();
        }

        @Override
        public String standard(String pack) {
            return STANDARD;
        }

        @Override
        public void choose(String pack, String level) {
            if (!has(pack) || !ALL.contains(level) || level.equals(of(pack))) return;
            try {
                Shaders.writeOptions(pack, with(Shaders.readOptions(pack), level));
            } catch (IOException e) {
                Log.warn("the quality of " + pack + " was not written: " + e);
                return;
            }
            choosing = true;
            try {
                Shaders.applyOptions(pack);
            } finally {
                choosing = false;
            }
        }

        @Override
        public String drawing() {
            String p = Shaders.packName();
            return Shaders.enabled() && has(p) ? p : null; // also while it is being made
        }

        @Override
        public boolean changing() {
            return Shaders.changing();
        }
    }
}
