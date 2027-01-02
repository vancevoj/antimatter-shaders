package rip.antimatter.shaders.gui;

import rip.antimatter.early.Glow;

/**
 * What the shader screens draw beyond the controls of Video Settings: the chosen pack, the rows of the list, the line of a build, links to other pages. Rectangles with four corner colours and text,
 * the same in every version of the game. Nothing here runs while the screens are closed. Render thread.
 */
final class Light {
    private static final int INK = 0x050507, SNOW = 0xF7F9FF;
    static final float BRIGHT = 1f, QUIET = .62f, OFF = .38f;

    private static float dt, lampX = -4000, lampY = -4000;
    private static double time;
    private static long last;

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private Light() {
    }

    /** What a row or a link remembers from one picture to the next. */
    static final class State {
        float hover, on;
        boolean fresh = true;
    }

    /** What the panel of the chosen pack remembers. */
    static final class Stage {
        float share;
        boolean fresh = true;
    }

    /** Once per picture, before anything else. */
    static void frame(float x, float y) {
        long now = System.nanoTime();
        boolean first = last == 0 || now - last > 400_000_000L;
        dt = first ? 0 : (now - last) / 1e9f;
        last = now;
        time += dt;
        lampX = x;
        lampY = y;
    }

    private static float go(float from, float to, float speed) {
        return to - (to - from) * (float) Math.exp(-speed * dt);
    }

    private static float near(float x, float y) {
        float dx = x - lampX, dy = y - lampY;
        return .5f * (float) Math.exp(-(dx * dx + dy * dy) / 2600);
    }

    static int white(float alpha) {
        return alpha <= 0 ? SNOW : Math.min(255, (int) (alpha * 255)) << 24 | SNOW;
    }

    private static int ink(float alpha) {
        return Math.min(255, (int) (alpha * 255)) << 24 | INK;
    }

    private static void box(Glow.Canvas c, float x0, float y0, float x1, float y1, int argb) {
        if (x1 > x0 && y1 > y0 && argb >>> 24 != 0) c.quad(x0, y0, x1, y1, argb, argb, argb, argb);
    }

    private static final float[] FALL = {1, .52f, .22f, .06f, 0};

    /** A little light around a bright thing. */
    private static void halo(Glow.Canvas c, float x0, float y0, float x1, float y1, float r, float a) {
        a *= .5f;
        r *= .7f;
        if (a < .006f) return;
        int n = FALL.length - 1;
        for (int i = 0; i < n; i++) {
            float p = r * i / n, q = r * (i + 1) / n;
            int in = white(a * FALL[i]), out = white(a * FALL[i + 1]);
            if (x1 > x0) {
                c.quad(x0, y0 - q, x1, y0 - p, out, out, in, in);
                c.quad(x0, y1 + p, x1, y1 + q, in, in, out, out);
            }
            if (y1 > y0) {
                c.quad(x0 - q, y0, x0 - p, y1, out, in, out, in);
                c.quad(x1 + p, y0, x1 + q, y1, in, out, in, out);
            }
            for (int j = 0; j < n; j++) {
                float s = r * j / n, t = r * (j + 1) / n, d = fall(i, j) * a;
                if (d < .004f) continue;
                int a00 = white(d), a10 = white(fall(i + 1, j) * a), a01 = white(fall(i, j + 1) * a), a11 = white(fall(i + 1, j + 1) * a);
                c.quad(x1 + p, y1 + s, x1 + q, y1 + t, a00, a10, a01, a11);
                c.quad(x0 - q, y1 + s, x0 - p, y1 + t, a10, a00, a11, a01);
                c.quad(x1 + p, y0 - t, x1 + q, y0 - s, a01, a11, a00, a10);
                c.quad(x0 - q, y0 - t, x0 - p, y0 - s, a11, a01, a10, a00);
            }
        }
    }

    private static float fall(int i, int j) {
        float d = (float) Math.sqrt(i * i + j * j), n = FALL.length - 1;
        if (d >= n) return 0;
        int k = (int) d;
        return FALL[k] + (FALL[k + 1] - FALL[k]) * (d - k);
    }

    static float line(Glow.Canvas c) {
        float p = c.pixel();
        return Math.max(1, Math.round(.5f / p)) * p;
    }

    /** Text with a little light around it. */
    static void text(Glow.Canvas c, String s, float x, float y, float scale, float alpha, float glow) {
        if (s.isEmpty() || alpha < .03f) return;
        if (glow > .02f) {
            float p = Math.max(c.pixel(), .5f);
            int g = white(.07f * glow * alpha);
            c.text(s, x - p, y, scale, g);
            c.text(s, x + p, y, scale, g);
            c.text(s, x, y - p, scale, g);
            c.text(s, x, y + p, scale, g);
        }
        c.text(s, x, y, scale, white(alpha));
    }

    static String cut(Glow.Canvas c, String s, float room) {
        if (c.width(s) <= room) return s;
        int n = s.length();
        while (n > 1 && c.width(s.substring(0, n) + "...") > room) n--;
        return s.substring(0, n) + "...";
    }

    // ---- frames

    /** A thin frame, a little brighter near the pointer. */
    private static void frame(Glow.Canvas c, float x, float y, float w, float h, float base, float light) {
        float t = line(c);
        int n = Math.max(1, Math.round(w / 10)), m = Math.max(1, Math.round(h / 10));
        for (int i = 0; i < n; i++) {
            float a = x + w * i / n, b = x + w * (i + 1) / n;
            int l = white(base + light * near(a, y)), r = white(base + light * near(b, y));
            c.quad(a, y, b, y + t, l, r, l, r);
            l = white(base + light * near(a, y + h));
            r = white(base + light * near(b, y + h));
            c.quad(a, y + h - t, b, y + h, l, r, l, r);
        }
        for (int i = 0; i < m; i++) {
            float a = y + h * i / m, b = y + h * (i + 1) / m;
            int u = white(base + light * near(x + w, a)), d = white(base + light * near(x + w, b));
            c.quad(x + w - t, a, x + w, b, u, u, d, d);
            u = white(base + light * near(x, a));
            d = white(base + light * near(x, b));
            c.quad(x, a, x + t, b, u, u, d, d);
        }
    }

    // ---- the chosen pack

    /** The panel above the list. {@code share}: of a build that runs, below 0: none. {@code room}: how far the words may go. */
    static void stage(Glow.Canvas c, Stage s, float x, float y, float w, float h, String name, String state, boolean on, float share, float room) {
        boolean busy = share >= 0;
        if (s.fresh || !busy) s.share = Math.max(0, share);
        s.fresh = !busy;
        if (busy) s.share = Math.max(s.share, go(s.share, share, 14));
        box(c, x, y, x + w, y + h, ink(.7f));
        if (on) {
            halo(c, x, y, x + w, y + h, 7, .1f);
            box(c, x, y, x + w, y + h, white(.05f));
        }
        frame(c, x, y, w, h, on ? .6f : .17f, .5f);
        float k = clamp(room / Math.max(1, c.width(name)), 1, 1.25f);
        text(c, cut(c, name, room / k), x + 8, y + 7 - (k > 1 ? 1 : 0), k, on ? BRIGHT : QUIET + .12f, on ? .6f : 0);
        text(c, cut(c, state, room), x + 8, y + 20, 1, on ? .72f : .5f, 0);
        if (busy) progress(c, x, y + h, w, s.share, 1);
    }

    /** In the game: a pack is made ready. */
    static void building(Glow.Canvas c, Stage s, int width, String name, String state, float share) {
        if (s.fresh) {
            s.fresh = false;
            s.share = share;
        }
        s.share = Math.max(share < s.share - .3f ? share : s.share, go(s.share, share, 14)); // another build starts from the left again
        float w = clamp(Math.max(c.width(name), c.width(state)) + 24, 160, Math.max(160, Math.min(280, width - 40))), h = 30, x = Math.round((width - w) / 2), y = 8;
        halo(c, x, y, x + w, y + h, 10, .1f);
        box(c, x, y, x + w, y + h, ink(.84f));
        frame(c, x, y, w, h, .3f, 0);
        String n = cut(c, name, w - 16), t = cut(c, state, w - 16);
        text(c, n, x + (w - c.width(n)) / 2, y + 5, 1, 1, .6f);
        text(c, t, x + (w - c.width(t)) / 2, y + 16, 1, QUIET, 0);
        progress(c, x, y + h, w, s.share, 1);
    }

    /** In the game: what a switch did. */
    static void said(Glow.Canvas c, int width, String words, float alpha) {
        String s = cut(c, words, Math.max(100, width - 60));
        float w = c.width(s) + 24, h = 18, x = Math.round((width - w) / 2), y = 8;
        halo(c, x, y, x + w, y + h, 10, .1f * alpha);
        box(c, x, y, x + w, y + h, ink(.84f * alpha));
        frame(c, x, y, w, h, .3f * alpha, 0);
        text(c, s, x + 12, y + 5, 1, alpha, .6f * alpha);
    }

    /** A gradient from left to right, cut at the edges. */
    private static void band(Glow.Canvas c, float x0, float x1, float left, float right, float y0, float y1, float from, float to) {
        float a = Math.max(x0, left), b = Math.min(x1, right);
        if (b <= a) return;
        float p = from + (to - from) * (a - x0) / (x1 - x0), q = from + (to - from) * (b - x0) / (x1 - x0);
        c.quad(a, y0, b, y1, white(p * .4f), white(q * .4f), white(p), white(q));
    }

    /** The line of a build, centred on {@code y}: what is done is bright, light runs along it towards its end. */
    static void progress(Glow.Canvas c, float x, float y, float w, float share, float alpha) {
        float t = Math.max(1, line(c)), head = x + w * clamp(share, 0, 1);
        box(c, x, y - t, x + w, y, ink(.8f * alpha));
        box(c, x, y - t, x + w, y, white(.16f * alpha));
        halo(c, x, y - t, head, y, 7, .28f * alpha);
        box(c, x, y - t, head, y, white(.72f * alpha));
        float at = x + (w + 90) * (float) (time * .75 % 1) - 45;
        band(c, at - 45, at, x, head, y - t, y, 0, alpha);
        band(c, at, at + 8, x, head, y - t, y, alpha, 0);
        halo(c, head - 1, y - t, head, y, 9, .75f * alpha);
        box(c, head - 1.5f, y - t - .5f, head, y + .5f, white(alpha));
    }

    // ---- rows and links

    private static void settle(State s, boolean on, boolean hot) {
        if (s.fresh) {
            s.fresh = false;
            s.on = on ? 1 : 0;
        }
        s.hover = hot ? 1 : 0;
        s.on = on ? 1 : 0;
    }

    /** The core has the squares that run through a chosen control. */
    private static boolean kit = true;

    /** The squares inside, or a little light with a core from before them. */
    private static void ripple(Glow.Canvas c, Glow.State s, float x, float y, float w, float h, boolean hot) {
        if (kit) {
            try {
                Glow.touch(s, hot);
                Glow.ripple(c, s, x, y, w, h);
                return;
            } catch (NoSuchMethodError olderCore) {
                kit = false;
            }
        }
        if (hot) box(c, x, y, x + w, y + h, white(.08f));
    }

    /** A pack in the list. {@code chosen}: it is the one above. {@code tag}: what it says at its end, or empty. */
    static void row(Glow.Canvas c, Glow.State s, float x, float y, float w, float h, String name, String tag, boolean chosen, boolean hot) {
        box(c, x, y, x + w, y + h, ink(.5f));
        if (chosen) box(c, x, y, x + w, y + h, white(.07f));
        ripple(c, s, x, y, w, h, hot);
        frame(c, x, y, w, h, hot ? .7f : chosen ? .5f : .05f, .4f);
        float end = x + w - 7, ty = y + (h - 8) / 2;
        if (!tag.isEmpty()) {
            int tw = c.width(tag);
            text(c, tag, end - tw, ty, 1, BRIGHT, .4f);
            float m = y + h / 2, d = end - tw - 8;
            halo(c, d, m - 1.5f, d + 3, m + 1.5f, 6, .4f);
            box(c, d, m - 1.5f, d + 3, m + 1.5f, white(1));
            end = d - 7;
        }
        text(c, cut(c, name, end - x - 7), x + 7, ty, 1, hot || chosen || !tag.isEmpty() ? BRIGHT : QUIET + .08f, 0);
    }

    /** The way to another page: a plate like every button, with an arrow at its end. */
    static void link(Glow.Canvas c, Glow.State s, float x, float y, float w, float h, String name, boolean active, boolean hot) {
        boolean lit = hot && active;
        box(c, x, y, x + w, y + h, ink(.62f));
        ripple(c, s, x, y, w, h, lit);
        frame(c, x, y, w, h, lit ? .77f : active ? .17f : .09f, active ? .75f : .25f);
        text(c, cut(c, name, w - 22), x + 7, y + (h - 8) / 2, 1, active ? 1 : .45f, 0);
        float ax = x + w - 12, m = y + h / 2;   // an arrow of small squares
        int k = white(lit ? 1 : active ? .7f : .3f);
        for (int i = -2; i <= 2; i++) box(c, ax + 2 - Math.abs(i), m + i - .5f, ax + 3.5f - Math.abs(i), m + i + .5f, k);
    }

    /** Words among the settings that cannot be changed: a pack explains something. */
    static void note(Glow.Canvas c, float x, float y, float w, float h, String words) {
        String s = cut(c, words, w - 8);
        float tw = c.width(s), m = y + h / 2, a = x + (w - tw) / 2 - 6, b = x + (w + tw) / 2 + 6, t = line(c);
        if (a > x + 6) {
            c.quad(x, m, a, m + t, white(0), white(.3f), white(0), white(.3f));
            c.quad(b, m, x + w, m + t, white(.3f), white(0), white(.3f), white(0));
        }
        text(c, s, x + (w - tw) / 2, y + (h - 8) / 2, 1, .8f, .3f);
    }

    /** A line of small words that can be clicked. */
    static void hint(Glow.Canvas c, State s, float x, float y, float w, String words, boolean hot) {
        settle(s, true, hot);
        String all = cut(c, words, w - 10);
        float tw = c.width(all), t = line(c);
        text(c, all, x, y, 1, .8f + .2f * s.hover, 0);
        if (hot) box(c, x, y + 9, x + tw, y + 9 + t, white(.9f));
        for (int i = -2; i <= 2; i++) box(c, x + tw + 5 - Math.abs(i), y + 4 + i - .5f, x + tw + 6.5f - Math.abs(i), y + 4 + i + .5f, white(.6f + .4f * s.hover));
    }

    /** The head of a block of messages: a small lamp, its words, and a line that runs out. */
    static void head(Glow.Canvas c, float x, float y, float w, String words) {
        String s = cut(c, words, w - 14);
        halo(c, x, y + 2.5f, x + 3, y + 5.5f, 6, .4f);
        box(c, x, y + 2.5f, x + 3, y + 5.5f, white(1));
        text(c, s, x + 8, y, 1, 1, .6f);
        float from = x + 13 + c.width(s);
        if (from < x + w) c.quad(from, y + 4, x + w, y + 4 + line(c), white(.4f), white(0), white(.4f), white(0));
    }

    /** Behind a line that a pack wrote. */
    static void quote(Glow.Canvas c, float x, float y, float w, float h) {
        box(c, x, y, x + w, y + h, white(.05f));
    }
}
