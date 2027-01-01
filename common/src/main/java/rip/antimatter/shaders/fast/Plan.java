package rip.antimatter.shaders.fast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What one frame runs for a pack at one quality level under one set of conditions: the passes that matter, fused
 * into as few steps as possible, and the textures they need. Pure data, built once per (level, conditions) and cached.
 *
 * <ol>
 *   <li>Candidates: passes whose level range holds the level and whose conditions hold (and that can run here: a
 *       compute pass without compute support needs a fragment fallback).</li>
 *   <li>Binding: each input reads the nearest earlier candidate that writes the value. A required input nobody
 *       writes drops the pass (and so on down the chain); an optional one is absent (AM_HAS gives 0).</li>
 *   <li>Liveness: from the pass that writes screen backwards. A pass nobody reads does not run.</li>
 *   <li>Fusion: a chain of fragment passes at the same size where each value is read only by the next passes of the
 *       chain at their own pixel (AM_LOAD) becomes one program; the values in between never touch memory.</li>
 *   <li>Aliasing: values whose lifetimes do not overlap share a texture (same format and size).</li>
 * </ol>
 * No pass writes screen: the plan is direct (the world draws straight into Minecraft's target, no pass at all).
 */
public final class Plan {
    /** One program run: a fused chain of passes (one member when nothing fused). */
    public static final class Step {
        public final List<FastPack.Pass> members = new ArrayList<>();
        /** Texture inputs of the whole step (values read from memory), by key (value, or value_prev). */
        public final Map<String, Binding> inputs = new java.util.LinkedHashMap<>();
        /** Optional inputs that are absent this frame (keys). */
        public final Set<String> absent = new HashSet<>();
        /** Values computed inside the step (fused): GLSL names of the members' outputs except the last. */
        public final Set<String> internal = new HashSet<>();
        /** Texture slot written (index into {@link Plan#slots}); -1 for screen. */
        public int slot = -1;
        /** The step reads a history value (the engine passes am_reset). */
        public boolean readsHistory;

        public FastPack.Pass last() {
            return members.get(members.size() - 1);
        }

        /** Runs as a compute dispatch (its pass has a compute file and the driver has compute). */
        public boolean compute;

        public boolean compute() {
            return compute;
        }

        public String name() {
            StringBuilder sb = new StringBuilder();
            for (FastPack.Pass p : members) {
                if (sb.length() > 0) {
                    sb.append('+');
                }
                sb.append(p.name);
            }
            return sb.toString();
        }

        @Override
        public String toString() {
            return name();
        }
    }

    /** Where a step input comes from. */
    public record Binding(String value, boolean prev, int slot, String builtin) {
    }

    /** A texture the plan needs: format and size class. History slots belong to one value and are never shared. */
    public record Slot(String format, float scale, int width, int height, String history, boolean nearest) {
        boolean shareable(Slot o) {
            return history == null && o.history == null && format.equals(o.format) && scale == o.scale && width == o.width
                    && height == o.height && nearest == o.nearest;
        }
    }

    public final int level;
    public final int conditions;
    public final List<Step> steps = new ArrayList<>();
    public final List<Slot> slots = new ArrayList<>();
    /** Built-in values some step reads: color, depth, normal, material. */
    public final Set<String> builtins = new LinkedHashSet<>();
    /** History value name to its slot. */
    public final Map<String, Integer> history = new HashMap<>();
    /** Passes that run, in order (for the log and the cost table). */
    public final List<FastPack.Pass> live = new ArrayList<>();

    private Plan(int level, int conditions) {
        this.level = level;
        this.conditions = conditions;
    }

    /** The plan without passes: the world draws straight into the screen. */
    public static Plan empty(int level, int conditions) {
        return new Plan(level, conditions);
    }

    public boolean direct() {
        return steps.isEmpty();
    }

    /**
     * Builds the plan. {@code compute}: the driver runs compute passes. {@code fuse}: fusion allowed (debug switch).
     * {@code noFuse}: passes that must stay alone (their fused program failed to compile).
     */
    public static Plan build(FastPack pack, int level, int conditions, boolean compute, boolean fuse, Set<String> noFuse, Set<String> disabled) {
        Plan plan = new Plan(level, conditions);
        // 1. candidates
        List<FastPack.Pass> cand = new ArrayList<>();
        for (FastPack.Pass p : pack.passes) {
            if (disabled.contains(p.name)) {
                continue;
            }
            if (level < p.minLevel || level > p.maxLevel) {
                continue;
            }
            if ((conditions & p.whenOn) != p.whenOn || (conditions & p.whenOff) != 0) {
                continue;
            }
            if (p.compute != null && !compute && p.fragment == null) {
                continue;
            }
            cand.add(p);
        }
        // 2. binding, dropping passes with a missing required input until nothing changes
        Map<FastPack.Pass, Map<FastPack.Input, FastPack.Pass>> bind;
        while (true) {
            bind = new HashMap<>();
            FastPack.Pass drop = null;
            Map<String, FastPack.Pass> writer = new HashMap<>();
            Map<String, FastPack.Pass> historyWriter = new HashMap<>();
            for (FastPack.Pass p : cand) {
                if (p.history) {
                    historyWriter.put(p.out, p);
                }
            }
            for (FastPack.Pass p : cand) {
                Map<FastPack.Input, FastPack.Pass> b = new HashMap<>();
                for (FastPack.Input in : p.inputs) {
                    FastPack.Pass w = in.prev() ? historyWriter.get(in.value()) : writer.get(in.value());
                    if (w == null && !in.prev() && FastPack.BUILTIN.contains(in.value())) {
                        continue;
                    }
                    if (w == null) {
                        if (!in.optional()) {
                            drop = p;
                            break;
                        }
                        continue;
                    }
                    b.put(in, w);
                }
                if (drop != null) {
                    break;
                }
                bind.put(p, b);
                writer.put(p.out, p);
            }
            if (drop == null) {
                break;
            }
            cand.remove(drop);
        }
        // 3. liveness from the screen writer (the last candidate writing screen)
        FastPack.Pass screen = null;
        for (FastPack.Pass p : cand) {
            if (p.screen()) {
                screen = p;
            }
        }
        if (screen == null) {
            return plan; // direct
        }
        Set<FastPack.Pass> live = new HashSet<>();
        List<FastPack.Pass> work = new ArrayList<>();
        live.add(screen);
        work.add(screen);
        while (!work.isEmpty()) {
            FastPack.Pass p = work.remove(work.size() - 1);
            for (FastPack.Pass w : bind.get(p).values()) {
                if (live.add(w)) {
                    work.add(w);
                }
            }
        }
        for (FastPack.Pass p : cand) {
            if (live.contains(p)) {
                plan.live.add(p);
            }
        }
        // readers of each pass's output among live passes (by producer)
        Map<FastPack.Pass, List<FastPack.Pass>> readers = new HashMap<>();
        for (FastPack.Pass p : plan.live) {
            for (FastPack.Pass w : bind.get(p).values()) {
                readers.computeIfAbsent(w, k -> new ArrayList<>()).add(p);
            }
        }
        // 4. fusion (greedy along the list)
        Step cur = null;
        for (FastPack.Pass p : plan.live) {
            boolean asCompute = p.compute != null && compute;
            if (cur != null && fuse && !asCompute && !cur.compute && canAppend(cur, p, bind, readers, noFuse)) {
                cur.internal.add(cur.last().out);
                cur.members.add(p);
                continue;
            }
            cur = new Step();
            cur.compute = asCompute;
            cur.members.add(p);
            plan.steps.add(cur);
        }
        // 5. inputs of each step, builtins, history and output slots with aliasing
        Map<FastPack.Pass, Integer> stepOf = new HashMap<>();
        for (int s = 0; s < plan.steps.size(); s++) {
            for (FastPack.Pass p : plan.steps.get(s).members) {
                stepOf.put(p, s);
            }
        }
        // last step reading each producer
        Map<FastPack.Pass, Integer> lastRead = new HashMap<>();
        for (FastPack.Pass p : plan.live) {
            for (Map.Entry<FastPack.Input, FastPack.Pass> e : bind.get(p).entrySet()) {
                if (!e.getKey().prev()) {
                    lastRead.merge(e.getValue(), stepOf.get(p), Math::max);
                }
            }
        }
        List<Integer> slotFreeAfter = new ArrayList<>(); // step index after which the slot is free again
        for (int s = 0; s < plan.steps.size(); s++) {
            Step st = plan.steps.get(s);
            FastPack.Pass out = st.last();
            if (out.screen()) {
                continue;
            }
            Slot want = new Slot(out.format, out.scale, out.width, out.height, out.history ? out.out : null, out.nearest);
            int slot = -1;
            if (want.history() == null) {
                for (int k = 0; k < plan.slots.size(); k++) {
                    if (plan.slots.get(k).shareable(want) && slotFreeAfter.get(k) < s) {
                        slot = k;
                        break;
                    }
                }
            }
            if (slot < 0) {
                plan.slots.add(want);
                slotFreeAfter.add(Integer.MAX_VALUE);
                slot = plan.slots.size() - 1;
                if (want.history() != null) {
                    plan.history.put(out.out, slot);
                }
            }
            st.slot = slot;
            slotFreeAfter.set(slot, want.history() != null ? Integer.MAX_VALUE : lastRead.getOrDefault(out, s));
        }
        for (Step st : plan.steps) {
            Set<String> inside = new HashSet<>();
            for (FastPack.Pass p : st.members) {
                Map<FastPack.Input, FastPack.Pass> b = bind.get(p);
                for (FastPack.Input in : p.inputs) {
                    String g = in.key();
                    if (inside.contains(g) && !in.prev()) {
                        continue; // computed by an earlier member
                    }
                    FastPack.Pass w = b.get(in);
                    if (w == null) {
                        if (!in.prev() && FastPack.BUILTIN.contains(in.value())) {
                            st.inputs.putIfAbsent(g, new Binding(in.value(), false, -1, in.value()));
                            plan.builtins.add(in.value());
                        } else {
                            st.absent.add(g);
                        }
                        continue;
                    }
                    if (in.prev()) {
                        st.readsHistory = true;
                        st.inputs.putIfAbsent(g, new Binding(in.value(), true, plan.history.get(w.out), null));
                    } else {
                        st.inputs.putIfAbsent(g, new Binding(in.value(), false, plan.steps.get(stepOf.get(w)).slot, null));
                    }
                }
                inside.add(p.out);
            }
        }
        return plan;
    }

    /**
     * True when {@code p} can join the step: both fragment passes at the same size, every value made inside the step
     * so far is read only by members (and {@code p}) at their own pixel, and none of them is screen or history.
     */
    private static boolean canAppend(Step st, FastPack.Pass p, Map<FastPack.Pass, Map<FastPack.Input, FastPack.Pass>> bind,
                                     Map<FastPack.Pass, List<FastPack.Pass>> readers, Set<String> noFuse) {
        if (noFuse.contains(p.name) || p.fragment == null) {
            return false;
        }
        FastPack.Pass first = st.members.get(0);
        if (first.fragment == null || noFuse.contains(first.name) || !first.sameSize(p)) {
            return false;
        }
        Set<FastPack.Pass> group = new HashSet<>(st.members);
        group.add(p);
        for (FastPack.Pass m : st.members) {
            if (m.screen() || m.history) {
                return false;
            }
            for (FastPack.Pass r : readers.getOrDefault(m, List.of())) {
                if (!group.contains(r)) {
                    return false;
                }
                // the reader reads m's value only at its own pixel
                for (Map.Entry<FastPack.Input, FastPack.Pass> e : bind.get(r).entrySet()) {
                    if (e.getValue() == m && (e.getKey().prev() || !r.pointwise(e.getKey().glsl()))) {
                        return false;
                    }
                }
            }
        }
        // p must actually continue the chain (read something made inside the step)
        for (FastPack.Pass w : bind.get(p).values()) {
            if (group.contains(w) && w != p) {
                return true;
            }
        }
        return false;
    }

    public String describe() {
        if (direct()) {
            return "direct (no pass: the world draws straight into the screen)";
        }
        StringBuilder sb = new StringBuilder();
        for (Step s : steps) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(s.name());
            if (s.compute()) {
                sb.append(" (compute)");
            }
        }
        return sb + "; " + slots.size() + " textures, reads " + builtins;
    }
}
