package rip.antimatter.shaders.pack;

import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.glsl.Rebuild;
import rip.antimatter.shaders.uniform.Uniforms;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntPredicate;

/** What changes in the programs of a pack that draws a smaller picture ({@link Rebuild}). Only text: any thread. */
public final class SmallTexts {
    private final ShaderPack pack;
    private final Set<String> counted, sized, steps;
    private Set<String> calls = Set.of();
    private final boolean moves;

    public SmallTexts(ShaderPack pack, String folder) {
        this.pack = pack;
        Map<String, String> made = Uniforms.made(pack);
        counted = Rebuild.counted(made);
        sized = Rebuild.sized(made);
        steps = new HashSet<>(counted);
        steps.retainAll(sized);
        boolean moves;
        try {
            ShaderPack.Program land = pack.resolve(folder, "gbuffers_terrain");
            moves = land != null && Rebuild.moves(land.vsh(), pack.standard(), counted, steps);
            if (moves) calls = Rebuild.stepCalls(land.vsh(), pack.standard());
        } catch (IOException e) {
            moves = false;
        }
        this.moves = moves;
    }

    /** Every program of the pack before anything reads it. */
    public ShaderPack.Program change(ShaderPack.Program q) {
        String n = q.name(), v = q.vsh(), g = q.gsh(), f = q.fsh();
        if (n.startsWith("shadow")) return new ShaderPack.Program(n, q.folder(), Rebuild.steady(v), g == null ? null : Rebuild.steady(g), Rebuild.steady(f)); // parts of the shadow map that follow the view must not move with every frame
        if (n.startsWith("gbuffers_") || n.startsWith("dh_")) {
            Set<String> many = n.equals("gbuffers_line") || n.equals("gbuffers_basic") ? Set.of() : sized; // lines are as wide as so many pixels
            v = Rebuild.steady(moves ? Rebuild.still(v, counted, many) : v);
            if (g != null) g = Rebuild.steady(moves ? Rebuild.still(g, counted, many) : g);
        } else if (moves) {
            v = Rebuild.still(v, steps, Set.of());
            if (g != null) g = Rebuild.still(g, steps, Set.of());
        }
        return new ShaderPack.Program(n, q.folder(), v, g, moves ? Rebuild.unmoved(Rebuild.still(f, steps, Set.of()), calls) : f);
    }

    /** The same for what a pack with compute programs runs over the whole screen, which is read another way ({@link Compute}). */
    public void change(PackInfo info) {
        info.passes.forEach((group, programs) -> {
            // "begin" gets the matrices with the movement: packs keep a copy there for all that comes later (Alpha Piscium, Arc, Shrimple)
            boolean before = group.equals("setup") || group.startsWith("shadow");
            for (PackInfo.Program q : programs) {
                if (before) q.sources.replaceAll((stage, s) -> Rebuild.steady(s));
                if (moves) q.sources.replaceAll((stage, s) -> Rebuild.unmoved(Rebuild.still(s, steps, Set.of()), calls));
                for (PackInfo.Compute c : q.computes) {
                    if (before) c.source = Rebuild.steady(c.source);
                    if (moves) c.source = Rebuild.unmoved(Rebuild.still(c.source, steps, Set.of()), calls);
                }
            }
        });
    }

    /** The program of the pack that mixes the picture with the last one finds nothing there. */
    public void alone(Map<String, ShaderPack.Program> passes, IntPredicate kept, Map<String, List<String>> live) {
        String mixer = null, named = SmallPicture.mixes(pack);
        if (named != null) mixer = passes.containsKey(named) ? named : null;
        else if (moves) for (ShaderPack.Program q : passes.values()) {
            if (q.name().startsWith("composite") && Rebuild.mixes(q.vsh(), q.fsh(), pack.standard(), ShaderPack.drawBuffers(live.get(q.fsh())), ShaderPack::bufferIndex, b -> b < 16 && kept.test(b))) mixer = q.name();
        }
        if (mixer != null && named == null && Rebuild.measures(passes.get(mixer).fsh(), pack.standard(), ShaderPack.drawBuffers(live.get(passes.get(mixer).fsh())), ShaderPack::bufferIndex)) {
            Log.info("Its own " + mixer + " goes on mixing frames, its brightness depends on that");
            mixer = null;
        }
        if (mixer != null && named == null && !Rebuild.asks(passes.get(mixer).fsh(), pack.standard())) {
            Log.info("Its own " + mixer + " goes on mixing frames, it never asks whether a place lies outside the last picture");
            mixer = null;
        }
        if (mixer != null) {
            ShaderPack.Program q = passes.get(mixer);
            int way = Rebuild.way(pack.standard(), q.vsh(), q.fsh());
            ShaderPack.Program r = new ShaderPack.Program(q.name(), q.folder(), Rebuild.alone(q.vsh(), way, pack.standard()), q.gsh(), Rebuild.alone(q.fsh(), way, pack.standard()));
            passes.put(mixer, r);
            live.computeIfAbsent(r.vsh(), pack::live);
            live.computeIfAbsent(r.fsh(), pack::live);
        }
        Log.info("The full size comes from smaller pictures of several frames" + (mixer == null ? "" : ", its own " + mixer + " does not mix them any more"));
    }
}
