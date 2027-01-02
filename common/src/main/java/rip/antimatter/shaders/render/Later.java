package rip.antimatter.shaders.render;

import rip.antimatter.shaders.Log;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.concurrent.FutureTask;

/**
 * The programs nothing in the first picture asked for: translucent mobs, held blocks, rain, the glint of an enchantment. Each used to be made in the middle of the
 * picture that first needed it, up to one and a half seconds for one of them. Now they are made while the game goes on: the texts on a thread of their
 * own, the driver's work beside the frames, and at the end one instance a frame.
 *
 * <p>One that is needed before it is there is drawn by a relative for those few frames ({@link #standIn}), where both write the same buffers. Otherwise it is made at once, as before.
 * Render thread, except for {@link #texts}.
 */
public final class Later {
    /** Everything but the first picture's, the likeliest first. Roles that end up with a program that is there already cost nothing. */
    static final int[] ROLES = {Roles.ENTITIES_TRANSLUCENT, Roles.HAND_LAYER, Roles.BLOCK_LAYER, Roles.PARTICLES_TRANSLUCENT, Roles.ENTITY_SHADOW, Roles.SHADOW_ENTITIES, Roles.SHADOW_BLOCK,
            Roles.HAND_WATER, Roles.HAND_WATER_LAYER, Roles.GLINT, Roles.DAMAGED, Roles.WEATHER, Roles.BLOCK_TRANSLUCENT, Roles.BLOCK_LAYER_TRANSLUCENT, Roles.ENTITIES_LAYER,
            Roles.ENTITIES_LAYER_TRANSLUCENT, Roles.EYES, Roles.ENTITIES_GLOWING, Roles.SKY_COLOR, Roles.SKY_TEX_COLOR, Roles.BEACON, Roles.LINES, Roles.LIGHTNING, Roles.SHADOW_BLOCK_LAYER,
            Roles.SHADOW_ENTITIES_LAYER, Roles.END_PORTAL};
    /** Who can draw for whom: the same vertex format and nearly the same look. The buffers are compared for each pack. */
    private static final int[] RELATIVE = new int[Roles.COUNT];

    static {
        Arrays.fill(RELATIVE, -1);
        RELATIVE[Roles.ENTITIES_TRANSLUCENT] = RELATIVE[Roles.ENTITIES_GLOWING] = RELATIVE[Roles.EYES] = Roles.ENTITIES;
        RELATIVE[Roles.BLOCK_TRANSLUCENT] = Roles.BLOCK;
        RELATIVE[Roles.HAND_WATER] = Roles.HAND;
        RELATIVE[Roles.PARTICLES_TRANSLUCENT] = RELATIVE[Roles.WEATHER] = Roles.PARTICLES;
        RELATIVE[Roles.BLOCK_LAYER_TRANSLUCENT] = RELATIVE[Roles.ENTITIES_LAYER] = Roles.BLOCK_LAYER;
        RELATIVE[Roles.ENTITIES_LAYER_TRANSLUCENT] = Roles.ENTITIES_LAYER;
        RELATIVE[Roles.HAND_WATER_LAYER] = Roles.HAND_LAYER;
        RELATIVE[Roles.SHADOW_BLOCK] = Roles.SHADOW_ENTITIES;
        RELATIVE[Roles.SHADOW_BLOCK_LAYER] = Roles.SHADOW_ENTITIES_LAYER;
    }

    static int relative(int role) {
        return RELATIVE[role];
    }

    /** What the steps need from a pack's pipeline; a test has one without a driver. */
    interface Maker {
        /** The role has its program, or none. */
        boolean settled(int role);

        /** Programs can be started ahead. An older core cannot, and a driver that keeps no binaries: there each is made when it is needed. */
        boolean ahead();

        /** Its text goes among those waiting for the driver. False: the pack has nothing for it. Any thread. */
        boolean text(int role) throws Exception;

        /** One more to the driver, false: that was all. */
        boolean startNext();

        boolean linking();

        /** All the buffers it writes are there: making it changes nothing for the others. After {@link #text}. */
        boolean room(int role);

        void make(int role);

        /** The other one is made, writes the same buffers and is mixed with what is there in the same way. After {@link #text}. */
        boolean alike(int role, int other);

        /** Everything is made. */
        void over();
    }

    private enum Stage { WAIT, TEXTS, START, LINKING, MAKE, OVER }

    /** Pictures after the first one before anything is done: the first ones have enough to do. */
    static final int AFTER = 20;
    /** A relative stands in no longer than this, whatever the driver does. */
    static final long LONGEST_NS = 20_000_000_000L;

    private final Maker maker;
    private final long begun;
    private final boolean[] known = new boolean[Roles.COUNT];
    private final ArrayDeque<Integer> left = new ArrayDeque<>();
    private Stage stage = Stage.WAIT;
    private FutureTask<Void> texts;
    private volatile boolean stopped;
    private int pictures, made;
    private long worked;

    Later(Maker maker, long now) {
        this.maker = maker;
        begun = now;
    }

    /** After a picture, until {@code until} (System.nanoTime) or until there is something to wait for. True: everything is there. */
    boolean step(long until) {
        long t0 = System.nanoTime();
        try {
            do {
                if (!step()) break;
            } while (System.nanoTime() < until);
        } catch (Throwable t) {
            Log.warn("programs for later: " + t);
            finish();
        }
        worked += System.nanoTime() - t0;
        return stage == Stage.OVER;
    }

    private boolean step() {
        switch (stage) {
            case WAIT -> {
                if (++pictures < AFTER) return false;
                if (!maker.ahead()) {
                    finish();
                    return false;
                }
                for (int r : ROLES) if (!maker.settled(r)) left.add(r);
                int[] roles = left.stream().mapToInt(Integer::intValue).toArray();
                texts = new FutureTask<>(() -> texts(roles), null);
                Thread t = new Thread(texts, "Antimatter Shaders later");
                t.setDaemon(true);
                t.setPriority(Thread.MIN_PRIORITY);
                t.start();
                stage = Stage.TEXTS;
                return false;
            }
            case TEXTS -> {
                if (!texts.isDone()) return false;
                stage = Stage.START;
            }
            case START -> {
                if (!maker.startNext()) stage = Stage.LINKING;
                if (!maker.ahead()) finish();
            }
            case LINKING -> {
                if (maker.linking()) return false;
                stage = Stage.MAKE;
            }
            case MAKE -> {
                Integer r = left.poll();
                if (r == null) {
                    finish();
                    return false;
                }
                // one that writes a buffer the pack has not needed yet waits for its first use: a new buffer is work for all
                if (maker.settled(r) || !known[r] || !maker.room(r)) return true;
                maker.make(r);
                made++;
                return false; // one a frame
            }
            case OVER -> {
                return false;
            }
        }
        return true;
    }

    private void texts(int[] roles) {
        for (int r : roles) {
            if (stopped) return;
            try {
                known[r] = maker.text(r);
            } catch (Exception e) {
                // told when it is made
            }
        }
    }

    /**
     * Who draws a role whose own program is still on its way, -1: nobody, it is made now. Only between the texts and the end of the driver's work; a finished
     * program is made in a moment.
     */
    int standIn(int role, long now) {
        if (stage != Stage.START && stage != Stage.LINKING || now - begun > LONGEST_NS) return -1;
        int other = RELATIVE[role];
        return other >= 0 && known[role] && maker.alike(role, other) ? other : -1;
    }

    private void finish() {
        if (stage == Stage.OVER) return;
        stage = Stage.OVER;
        if (made > 0) Log.info(made + " more programs made beside the game, " + worked / 1_000_000 + " ms of it on the render thread");
        maker.over();
    }

    /** The pack goes, or rests while shaders are off. */
    void stop() {
        stopped = true;
        stage = Stage.OVER;
    }
}
