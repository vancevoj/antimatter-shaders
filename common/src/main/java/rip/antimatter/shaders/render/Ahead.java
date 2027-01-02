package rip.antimatter.shaders.render;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;

/** A pack that is made before anybody asks for it, only to have its programs on the disk. Whoever needs the computer for something else stops it at once. */
public final class Ahead {
    private ThreadPoolExecutor pool;
    private boolean stopped;

    /** These threads do the work from now on. */
    public synchronized void by(ThreadPoolExecutor pool) {
        this.pool = pool;
        if (stopped) stop();
    }

    /** What has begun is finished, nothing else begins, and who waits for it is told. */
    public synchronized void stop() {
        stopped = true;
        drain();
    }

    /** Nothing else begins. */
    public synchronized void drain() {
        if (pool == null) return;
        pool.shutdown(); // not shutdownNow: an interrupted thread loses the file it is writing
        List<Runnable> left = new ArrayList<>();
        pool.getQueue().drainTo(left);
        for (Runnable r : left) if (r instanceof Future<?> f) f.cancel(false);
    }

    public synchronized boolean stopped() {
        return stopped;
    }

    public void check() {
        if (stopped()) throw new CancellationException("not wanted any more");
    }
}
