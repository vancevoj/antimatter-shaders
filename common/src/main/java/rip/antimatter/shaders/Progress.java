package rip.antimatter.shaders;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/** How far a pack is while it is made ready: what is being done, and how many programs are through. Any thread counts, the screens read. */
public final class Progress {
    public enum Step { READING, TRANSLATING, COMPILING, WORLD }

    /** The one of the build that runs on this thread (its helpers get it handed on). */
    public static final ThreadLocal<Progress> MINE = new ThreadLocal<>();

    /** The player switched shaders off while the pack was built. What is finished lies in the caches, the next build takes it from there. */
    public static final class Stopped extends RuntimeException {
        public Stopped() {
            super("stopped", null, false, false);
        }
    }

    private volatile Step step = Step.READING;
    private volatile int all;
    private volatile float from = .02f, to = .02f;
    private final AtomicInteger done = new AtomicInteger();
    /** After every program, on the thread that makes them: only set where the game stands still meanwhile. */
    private final Runnable seen;
    private final BooleanSupplier stop;

    public Progress(Runnable seen) {
        this(seen, () -> false);
    }

    /** {@code stop}: asked at the places where the build may end early. */
    public Progress(Runnable seen, BooleanSupplier stop) {
        this.seen = seen;
        this.stop = stop;
    }

    /** A step begins that takes the line of the build {@code from} here {@code to} there. Nothing happens where no build is watched. */
    public static void begin(Step step, int all, float from, float to) {
        Progress p = MINE.get();
        if (p == null) return;
        if (p.stop.getAsBoolean()) throw new Stopped();
        p.start(step, all, from, to);
    }

    public static void one() {
        Progress p = MINE.get();
        if (p != null) p.count();
    }

    public void start(Step step, int all, float from, float to) {
        start(step, all, from, to, 0);
    }

    /** {@code already}: this many are there from an earlier start. */
    public void start(Step step, int all, float from, float to, int already) {
        done.set(already);
        this.all = all;
        this.from = from;
        this.to = to;
        this.step = step;
        if (seen != null) seen.run();
    }

    public void count() {
        done.incrementAndGet();
        if (seen != null) seen.run();
    }

    /** Still at it: long work that is not a program of its own. Like {@link #begin} a place where the build may be stopped. */
    public static void alive() {
        Progress p = MINE.get();
        if (p == null) return;
        if (p.stop.getAsBoolean()) throw new Stopped();
        if (p.seen != null) p.seen.run();
    }

    /** More was found to do. */
    public void of(int all) {
        this.all = all;
    }

    public Step step() {
        return step;
    }

    public int all() {
        return all;
    }

    public int done() {
        return Math.min(done.get(), all);
    }

    /** From 0 to 1 over all steps. */
    public float share() {
        return all <= 0 ? from : from + (to - from) * done() / all;
    }
}
