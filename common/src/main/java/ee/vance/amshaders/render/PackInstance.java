package ee.vance.amshaders.render;

import com.mojang.blaze3d.vertex.VertexFormat;
import ee.vance.antimatter.api.ShaderBridge;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceProvider;

import java.io.IOException;
import java.util.Map;

/**
 * A gbuffers program of the pack as an ordinary {@link ShaderInstance}: vanilla's draw paths (and Antimatter's, which
 * copy it into multi-draw variants, or draw it through the render core) set Minecraft's own uniforms and samplers, and
 * {@link #apply()} adds the pack's: its framebuffer (draw buffers), its textures, its uniforms and the per-draw values
 * (entityId, blockEntityId, renderStage, alpha test reference). {@code apply} runs right before every draw on every
 * path, so it is the before-draw hook ({@link ShaderBridge.HostShader}).
 */
public final class PackInstance extends ShaderInstance implements ShaderBridge.HostShader {
    final Pipeline pipeline;
    /** The role it was built for (others may share it: same program, format and alpha test); -1 for shadow programs. */
    public final int role;
    /** A shadow pass program (drawn into the shadow framebuffers, never the gbuffers ones). */
    public final boolean shadow;
    public final String program;
    final int[] drawBuffers;
    /** Pack sampler name to GLSL type, and to its unit (units from 3 up: Minecraft's own samplers take 0 to 2). */
    final Map<String, String> samplerTypes;
    final Map<String, Integer> samplerUnits;
    /** The format has no texture coordinate: Sampler0 is a white texel (the pack still multiplies by it). */
    final boolean whiteAlbedo;
    /** The format has no light coordinate: Sampler2 (the light map a pack reads at full light) is a white texel. */
    final boolean whiteLightmap;
    final Pipeline.ProgState prog;
    /** Its only effects are its outputs and discards (ShaderBridge.Host.onlyOutputs). */
    public boolean onlyOutputs;

    // fast path: sampler names, units and resolved textures (resolved again when the pipeline's texture generation moves)
    String[] samplerNames;
    String[] samplerGlsl;
    boolean[] samplerShadow;
    int[] units;
    int[] textures;
    int texGen = -1;
    /** The pack's own rules for blending, null: as the game has it. */
    Blending blending;
    int[] fboByMask;
    int fboGen = -1;

    // the next draw (set where the shader is asked for, read in apply)
    float nextAlpha = -1f;
    int nextStage;

    PackInstance(Pipeline pipeline, ResourceProvider provider, ResourceLocation id, VertexFormat format, int role, boolean shadow,
                 String program, int[] drawBuffers, Map<String, String> samplerTypes, Map<String, Integer> samplerUnits) throws IOException {
        super(provider, id, format);
        this.pipeline = pipeline;
        this.role = role;
        this.shadow = shadow;
        this.program = program;
        this.drawBuffers = drawBuffers;
        this.samplerTypes = samplerTypes;
        this.samplerUnits = samplerUnits;
        this.whiteAlbedo = !format.getElementAttributeNames().contains("UV0");
        this.whiteLightmap = !format.getElementAttributeNames().contains("UV2");
        this.prog = new Pipeline.ProgState(getId());
        this.nextStage = role >= 0 ? Roles.ALL[role].stage() : 0;
    }

    /** The uniform is the pack's: set by its pipeline, not by the game. */
    public boolean ownsUniform(String name) {
        return pipeline.ownsUniform(this, name);
    }

    /** Whoever draws next finds the game's blending again. */
    @Override
    public void clear() {
        super.clear();
        Blending.restore();
    }

    @Override
    public void apply() {
        Blending.restore();
        if (whiteAlbedo || whiteLightmap) {
            pipeline.whiteSamplers(this);
        }
        super.apply();
        pipeline.applyGbuffers(this);
    }

    private boolean closed;

    /**
     * Once only: the shadow pass's instances are also in the pipeline's list, and a second close freed the uniforms'
     * native buffers again and deleted a program name that may already belong to another program (GL_INVALID_VALUE in
     * glDeleteProgram, twice per pipeline with a shadow pass).
     */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        super.close();
    }
}
