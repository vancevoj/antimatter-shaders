package rip.antimatter.shaders.compat.dh;

import rip.antimatter.shaders.ShaderTrials;
import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.enums.config.EDhApiRenderingEngine;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiRenderPass;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiRendererMode;
import com.seibel.distanthorizons.api.interfaces.config.IDhApiConfig;
import com.seibel.distanthorizons.api.interfaces.override.rendering.IDhApiFramebuffer;
import com.seibel.distanthorizons.api.interfaces.override.rendering.IDhApiShaderProgram;
import com.seibel.distanthorizons.api.interfaces.render.IDhApiRenderProxy;
import com.seibel.distanthorizons.api.methods.events.DhApiEventRegister;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiAfterRenderEvent;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeApplyShaderRenderEvent;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeDeferredRenderEvent;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeFogRenderEvent;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeRenderEvent;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeRenderPassEvent;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeTextureClearEvent;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiCancelableEventParam;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiEventParam;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;
import com.seibel.distanthorizons.api.objects.DhApiResult;
import com.seibel.distanthorizons.api.objects.math.DhApiMat4f;
import com.seibel.distanthorizons.api.objects.math.DhApiVec3f;
import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.Shaders;
import rip.antimatter.shaders.compat.DistantHorizons;
import rip.antimatter.shaders.render.DhTerrain;
import rip.antimatter.shaders.render.Pipeline;
import rip.antimatter.shaders.uniform.FrameState;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL30C;

/**
 * The add-on's side of Distant Horizons' published API (DhApi, its override interfaces for shader mods and its render
 * events). Loaded by {@link DistantHorizons} only when DH is installed. Render thread for everything but init.
 */
public final class DhLink implements DistantHorizons.Link {
    private static final String WHO = "Antimatter Shaders";
    /** DH's depth texture as last handed to the framebuffer override, and whether it holds stencil. */
    private int depthTex;
    private boolean depthStencil;
    private int lastFbo;
    private boolean transparentPass;
    private boolean bound;
    private int beforeDepth;
    private boolean beforeMask;
    /** What the add-on set in DH's config through the API (cleared again when the pack stops drawing LODs). */
    private boolean configSet;
    private Boolean cloudsSet;
    private final Matrix4f scratch = new Matrix4f();
    private boolean toldFrame;
    private boolean applyLinked;
    private boolean applyFailed;
    private boolean fogLinked;
    private boolean textureWarning;
    private boolean toldDisabled;
    private boolean unlinkFailed;
    // Follow the player's DH renderer mode. A launch override can suppress the fallback
    // for shader packs whose fog or transparent surfaces do not blend correctly.
    private static final boolean COMPOSITE =
            Boolean.parseBoolean(System.getProperty("antimatter_shaders.dhComposite", "true"));
    private int lodFrames;
    private java.util.function.BooleanSupplier indoor;

    public DhLink() {
    }

    @Override
    public void init() {
        try {
            indoor = rip.antimatter.api.ShaderBridge.indoorTerrainCheck();
        } catch (NoSuchMethodError ignored) {
            // Older cores have no opt-in indoor check.
        }
        DhApiEventRegister.on(DhApiBeforeRenderEvent.class, new BeforeRender());
    }

    private final Program program = new Program();
    private final Framebuffer framebuffer = new Framebuffer();
    private boolean linked, programsFailed;

    // Inactive overrides alone can slow down DH's own OpenGL renderer.
    // Install them only after both pack programs have linked successfully.
    @Override
    public boolean connectPrograms() {
        if (linked) return true;
        if (programsFailed) return false;
        linkApply();
        if (!applyLinked || !fogLinked) return false;
        try {
            if (!DhApiEventRegister.on(DhApiAfterRenderEvent.class, new AfterRender()).success
                    || !DhApiEventRegister.on(DhApiBeforeRenderPassEvent.class, new BeforePass()).success
                    || !DhApiEventRegister.on(DhApiBeforeTextureClearEvent.class, new BeforeClear()).success
                    || !DhApiEventRegister.on(DhApiBeforeDeferredRenderEvent.class, new BeforeDeferred()).success) {
                throw new IllegalStateException("DH render events unavailable");
            }
            DhApi.overrides.bind(IDhApiShaderProgram.class, program);
            DhApi.overrides.bind(IDhApiFramebuffer.class, framebuffer);
            linked = true;
            return true;
        } catch (RuntimeException | LinkageError t) {
            programsFailed = true;
            disconnectPrograms();
            Log.warn("Distant Horizons: keeping the color composite: " + t);
            return false;
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"}) // the public off method takes Class<IDhApiEvent>
    private void disconnectPrograms() {
        linked = false;
        bound = transparentPass = false;
        beforeDepth = 0;
        depthTex = lastFbo = 0;
        DhApi.overrides.unbind(IDhApiShaderProgram.class, program);
        DhApi.overrides.unbind(IDhApiFramebuffer.class, framebuffer);
        DhApiEventRegister.off(DhApiAfterRenderEvent.class, (Class) AfterRender.class);
        DhApiEventRegister.off(DhApiBeforeRenderPassEvent.class, (Class) BeforePass.class);
        DhApiEventRegister.off(DhApiBeforeTextureClearEvent.class, (Class) BeforeClear.class);
        DhApiEventRegister.off(DhApiBeforeDeferredRenderEvent.class, (Class) BeforeDeferred.class);
    }

    private void linkApply() {
        if (applyLinked || applyFailed) return;
        try {
            applyLinked = DhApiEventRegister.on(DhApiBeforeApplyShaderRenderEvent.class, new BeforeApply()).success;
        } catch (RuntimeException | LinkageError e) {
            Log.warn("Distant Horizons apply event unavailable: " + e);
        }
        if (applyLinked && !fogLinked) {
            try {
                fogLinked = DhApiEventRegister.on(DhApiBeforeFogRenderEvent.class, new BeforeFog()).success;
            } catch (RuntimeException | LinkageError e) {
                Log.warn("Distant Horizons: could not intercept fog: " + e);
            }
        }
        if (!applyLinked) {
            applyFailed = true;
            Log.warn("Distant Horizons: keeping LODs out of shader frames because its apply pass cannot be intercepted");
        }
    }

    @Override
    public void packFrame() {
        if (COMPOSITE) linkApply();
    }

    @SuppressWarnings({"unchecked", "rawtypes"}) // the public off method takes Class<IDhApiEvent>
    private void unlinkApply() {
        if (!applyLinked || unlinkFailed) return;
        try {
            if (DhApiEventRegister.off(DhApiBeforeApplyShaderRenderEvent.class, (Class) BeforeApply.class).success) {
                applyLinked = false;
                if (fogLinked && DhApiEventRegister.off(DhApiBeforeFogRenderEvent.class, (Class) BeforeFog.class).success) {
                    fogLinked = false;
                }
            } else {
                unlinkFailed = true;
            }
        } catch (RuntimeException | LinkageError e) {
            unlinkFailed = true;
            // The callback does nothing outside an OptiFine pack frame.
            Log.warn("Distant Horizons: apply hook cleanup failed: " + e);
        }
    }

    private static IDhApiRenderProxy proxy() {
        return DhApi.Delayed.renderProxy;
    }

    @Override
    public boolean active() {
        IDhApiRenderProxy rp = proxy();
        IDhApiConfig c = DhApi.Delayed.configs;
        if (rp == null || c == null) {
            return false;
        }
        try {
            if (!Boolean.TRUE.equals(c.graphics().renderingEnabled().getValue())
                    || c.graphics().renderingMode().getValue() != EDhApiRendererMode.DEFAULT) {
                if (!toldDisabled) {
                    Log.info("Distant Horizons: renderer mode " + c.graphics().renderingMode().getValue()
                            + ", rendering enabled " + c.graphics().renderingEnabled().getValue()
                            + ". The pack respects DH settings.");
                    toldDisabled = true;
                }
                return false;
            }
            return openGlRenderer(rp);
        } catch (IllegalStateException e) {
            return false; // no renderer bound yet
        }
    }

    /** 1 once DH's API turned out to have no renderer queries (an older DH that only has its OpenGL renderer). */
    private static int legacyApi;

    /**
     * True when DH draws its LODs with its native OpenGL renderer. Older DH releases (2.4.3, shipped in Modrinth packs)
     * lack the engine and native renderer queries and only have that renderer.
     */
    private static boolean openGlRenderer(IDhApiRenderProxy rp) {
        if (legacyApi == 0) {
            try {
                return rp.isNativeRenderer() && (rp.getRenderingEngine() == EDhApiRenderingEngine.OPEN_GL || oldLayout && "API".equals(rp.getRenderingEngine().name()));
            } catch (NoSuchMethodError | NoClassDefFoundError olderApi) {
                legacyApi = 1;
                Log.info("Distant Horizons: API without renderer choice (" + olderApi.getMessage() + "), its OpenGL renderer is assumed");
            }
        }
        return true;
    }

    @Override
    public void frame(FrameState s, float partialTick, boolean packDraws) {
        IDhApiConfig c = DhApi.Delayed.configs;
        Integer chunks = c == null ? null : c.graphics().chunkRenderDistance().getValue();
        s.dhRenderDistance = chunks == null ? (int) s.far : chunks * 16;
        s.dhFogLinked = fogLinked;
        float near;
        try {
            near = proxy().getNearClipPlaneDistanceInBlocks(partialTick);
        } catch (RuntimeException e) {
            near = s.dhNear; // not ready yet
        }
        if (!(near > 0f)) {
            near = 0.05f;
        }
        // until DH's first render of the session hands over its far plane: past its render distance
        float far = s.dhFar > s.far ? s.dhFar : Math.max(s.dhRenderDistance * 1.6f, s.far * 2f);
        planes(s, near, far);
        if (packDraws != configSet) {
            configure(packDraws);
        }
    }

    /** The main projection with DH's clip planes (what DH draws with: the same field of view and aspect). */
    private static void planes(FrameState s, float near, float far) {
        s.dhNear = near;
        s.dhFar = far;
        s.dhProjection.set(s.projection);
        s.dhProjection.m22((far + near) / (near - far));
        s.dhProjection.m32(2f * far * near / (near - far));
    }

    /** DH's render parameters of this pass: its projection and planes for the pack's uniforms. */
    private void fromParam(DhApiRenderParam p) {
        DhTerrain dh = Shaders.dhTerrain();
        if (p == null || (dh == null && !COMPOSITE)) return;
        FrameState s = Shaders.frameState();
        if (s == null) {
            return;
        }
        if (p.nearClipPlane > 0f && p.farClipPlane > p.nearClipPlane) {
            if (p.dhProjectionMatrix != null) toMatrix(p.dhProjectionMatrix, scratch);
            boolean sane = p.dhProjectionMatrix != null && Math.abs(scratch.m00() - s.projection.m00()) < 1e-3f * Math.max(1f, Math.abs(s.projection.m00()))
                    && Math.abs(scratch.m23() + 1f) < 1e-4f;
            // A pack samples standard OpenGL depth. DH can supply a reversed
            // projection even when its FOV matches the main camera.
            if (dh == null && sane) {
                s.dhProjection.set(scratch);
                s.dhNear = p.nearClipPlane;
                s.dhFar = p.farClipPlane;
            } else {
                planes(s, p.nearClipPlane, p.farClipPlane);
            }
            s.dhProjection.invert(s.dhProjectionInv);
            if (!toldFrame) {
                toldFrame = true;
                Log.info(String.format(java.util.Locale.ROOT, "Distant Horizons: near %.2f, far %.1f, render distance %d blocks, its projection %s the main one",
                        p.nearClipPlane, p.farClipPlane, s.dhRenderDistance, dh != null ? "uses the pack depth range with" : sane ? "matches" : "does not match (rebuilt from the main one)"));
            }
        }
        try {
            if (dh != null && p.renderDefinition != null) {
                dh.format(p.renderDefinition.getTerrainVertexFormat().bytesPerVertex);
            }
        } catch (Throwable ignored) {
            // older API: 16 byte vertices
        }
    }

    /** DhApiMat4f fields are named row then column; JOML takes columns. */
    private static void toMatrix(DhApiMat4f m, Matrix4f out) {
        out.set(m.m00, m.m10, m.m20, m.m30,
                m.m01, m.m11, m.m21, m.m31,
                m.m02, m.m12, m.m22, m.m32,
                m.m03, m.m13, m.m23, m.m33);
    }

    /** The pack draws DH's LODs this frame. */
    private static boolean drawing() {
        return Shaders.dhTerrain() != null && !unreadable;
    }

    /** DH's land is in a layout a pack's program cannot read. */
    private static boolean unreadable;
    private boolean askedLayout;
    /** DH draws with {@link OldLayout}: its own OpenGL renderer still, but it calls that one of another mod. */
    private static volatile boolean oldLayout;

    /**
     * Whether a pack's program can read DH's land. When not, DH is asked for the layout with vertex buffers and builds its
     * land again; until then a pack's frames go without it. With shaders off it gets its own back.
     */
    private boolean readable(DhApiRenderParam p) {
        try {
            if (p == null || p.renderDefinition == null
                    || p.renderDefinition.getTerrainVertexFormat().name().startsWith("POS_META_COLOR_MATERIAL_NORMAL_TEXTURE")) return true;
            if (!askedLayout) {
                askedLayout = true;
                Log.info("Distant Horizons: its land comes as " + p.renderDefinition.getTerrainVertexFormat() + ", asking for vertex buffers");
                proxy().setRenderDefinitionOverrideAsync(new OldLayout(p.renderDefinition), WHO).whenComplete((r, t) -> {
                    if (t == null && r != null && r.success) oldLayout = true;
                    else Log.warn("Distant Horizons: no land with shader packs, it keeps its layout: " + (t != null ? t : r == null ? "no answer" : r.message));
                });
            }
            return false;
        } catch (NoSuchMethodError | NoSuchFieldError | NoClassDefFoundError olderApi) {
            return true; // only vertex buffers there
        }
    }

    /**
     * While the pack draws LODs: DH renders translucent LODs in a second pass (during the world's translucent terrain,
     * like gbuffers_water) and its SSAO is off (the pack does its own; DH's would darken its own texture nobody shows).
     * API values only: DH's config file is untouched and the values go back when the pack stops.
     */
    private void configure(boolean on) {
        configSet = on;
        IDhApiRenderProxy rp = proxy();
        IDhApiConfig c = DhApi.Delayed.configs;
        rp.setDeferTransparentRendering(on);
        if (!on && askedLayout) {
            askedLayout = oldLayout = false; // its own program reads only its own layout
            rp.clearRenderDefinitionOverrideAsync();
        }
        if (c != null) {
            if (on) {
                c.graphics().ambientOcclusion().enabled().setValue(false, WHO);
            } else {
                c.graphics().ambientOcclusion().enabled().clearValue();
            }
        }
        Log.info("Distant Horizons: " + (on ? "LODs drawn by the shader pack (translucent LODs deferred, DH's SSAO, fog and apply step aside)"
                : "LODs drawn by Distant Horizons itself"));
    }

    @Override
    public void restore() {
        if (linked) disconnectPrograms();
        unlinkApply();
        if (configSet) {
            configure(false);
        }
        packSettings(false);
    }

    @Override
    public int depthTexture() {
        IDhApiRenderProxy rp = proxy();
        if (rp == null) {
            return 0;
        }
        DhApiResult<Integer> r = rp.getDhDepthTextureGlId();
        int t = r != null && r.success && r.payload != null ? r.payload : 0;
        return t > 0 ? t : depthTex;
    }

    private int colorTexture() {
        IDhApiRenderProxy rp = proxy();
        DhApiResult<Integer> c = rp == null ? null : rp.getDhColorTextureGlId();
        return c != null && c.success && c.payload != null ? c.payload : 0;
    }

    private int depth() {
        int t = depthTexture();
        if (t != depthTex) {
            depthTex = t;
        }
        return t;
    }

    @Override
    public void packSettings(boolean cloudsOff) {
        IDhApiConfig c = DhApi.Delayed.configs;
        if (c == null) {
            return;
        }
        Boolean want = cloudsOff ? Boolean.FALSE : null;
        if (java.util.Objects.equals(want, cloudsSet)) {
            return;
        }
        cloudsSet = want;
        if (want == null) {
            c.graphics().genericRendering().cloudRenderingEnabled().clearValue();
        } else {
            c.graphics().genericRendering().cloudRenderingEnabled().setValue(false, WHO);
        }
    }

    @Override
    public String describe() {
        return "Distant Horizons " + DhApi.getModVersion() + (active() ? ", OpenGL renderer" : ", not drawing") + ", LOD frames through the pack " + lodFrames;
    }

    // ------------------------------------------------------------------ overrides

    /** DH's terrain program while the pack draws LODs: the pack's dh_terrain (opaque pass) or dh_water. */
    public final class Program implements IDhApiShaderProgram {
        @Override
        public boolean overrideThisFrame() {
            return drawing();
        }

        @Override
        public int getId() {
            DhTerrain dh = Shaders.dhTerrain();
            return dh == null ? 0 : dh.programId(transparentPass);
        }

        @Override
        public void free() {
        }

        @Override
        public void bind() {
            DhTerrain dh = Shaders.dhTerrain();
            FrameState s = Shaders.frameState();
            if (dh != null && s != null) {
                if (bound && dh.resume(transparentPass, depthTex)) return;
                dh.bind(transparentPass, depth(), s);
                bound = true;
            }
        }

        @Override
        public void unbind() {
            DhTerrain dh = Shaders.dhTerrain();
            if (dh != null) {
                dh.unbind();
            }
            bound = false;
        }

        @Override
        public void fillUniformData(DhApiRenderParam p) {
            boolean t = p.renderPass == EDhApiRenderPass.TRANSPARENT;
            fromParam(p);
            transparentPass = t;
            bound = false;
            bind(); // the pass's program, with this pass's matrices
        }

        @Override
        public void setModelOffsetPos(DhApiVec3f pos) {
            DhTerrain dh = Shaders.dhTerrain();
            FrameState s = Shaders.frameState();
            if (dh != null && s != null) {
                dh.modelOffset(s, pos.x, pos.y, pos.z);
            }
        }

        @Override
        public void bindVertexBuffer(int vbo) {
            DhTerrain dh = Shaders.dhTerrain();
            if (dh != null) {
                dh.vertexBuffer(vbo);
            }
        }

        @Override
        public int getPriority() {
            return 50;
        }
    }

    /** DH's render target while the pack draws LODs: the pack's gbuffers over DH's depth. */
    public final class Framebuffer implements IDhApiFramebuffer {
        @Override
        public boolean overrideThisFrame() {
            return drawing();
        }

        @Override
        public void bind() {
            DhTerrain dh = Shaders.dhTerrain();
            if (dh != null) {
                lastFbo = dh.scratch(depth(), colorTexture());
            }
        }

        @Override
        public void addDepthAttachment(int textureId, boolean isCombinedStencil) {
            if (depthTex != textureId) bound = false;
            depthTex = textureId;
            depthStencil = isCombinedStencil;
        }

        @Override
        public int getId() {
            DhTerrain dh = Shaders.dhTerrain();
            if (dh != null) {
                lastFbo = dh.targetId(depth(), colorTexture());
            }
            return lastFbo;
        }

        @Override
        public int getStatus() {
            return GL30C.GL_FRAMEBUFFER_COMPLETE;
        }

        @Override
        public void addColorAttachment(int textureIndex, int textureId) {
            // the pack's buffers are the colour targets
        }

        @Override
        public void destroy() {
        }

        @Override
        public int getPriority() {
            return 50;
        }
    }

    // ------------------------------------------------------------------ events

    public final class BeforeRender extends DhApiBeforeRenderEvent {
        @Override
        public void beforeRender(DhApiCancelableEventParam<DhApiRenderParam> e) {
            unreadable = Shaders.dhTerrain() != null && !readable(e.value);
            if (unreadable || Shaders.optifineFrame() && (!applyLinked || (!drawing() && !COMPOSITE))) {
                // Never let a DH apply pass replace the near depth buffer.
                e.cancelEvent();
            } else if (drawing()) {
                beforeDepth = GL11C.glGetInteger(GL11C.GL_DEPTH_FUNC);
                beforeMask = GL11C.glGetBoolean(GL11C.GL_DEPTH_WRITEMASK);
                fromParam(e.value);
                lodFrames++;
                // The translucent pass has a separate event and must still draw live water.
                if (e.value != null && e.value.renderPass != EDhApiRenderPass.TRANSPARENT
                        && Shaders.dhTerrain().replayLand(depth())) {
                    beforeDepth = 0;
                    e.cancelEvent();
                }
            } else if (indoor != null && !Shaders.enabled() && !Shaders.active() && indoor.getAsBoolean()) {
                e.cancelEvent();
            }
        }
    }

    // Restore Minecraft's incoming state, never DH's intermediate reversed
    // test. Leaving GREATER active rejects nearby blocks against clear depth.
    public final class AfterRender extends DhApiAfterRenderEvent {
        @Override
        public void afterRender(DhApiEventParam<Void> e) {
            if (beforeDepth != 0) {
                GL11C.glDepthFunc(beforeDepth);
                GL11C.glDepthMask(beforeMask);
                beforeDepth = 0;
            }
        }
    }

    public final class BeforePass extends DhApiBeforeRenderPassEvent {
        @Override
        public void beforeRender(DhApiEventParam<DhApiRenderParam> e) {
            bound = false;
            transparentPass = e.value.renderPass == EDhApiRenderPass.TRANSPARENT;
        }
    }

    /** DH clears its colour and depth targets: while the pack draws, its colour targets are the pack's buffers. */
    public final class BeforeClear extends DhApiBeforeTextureClearEvent {
        @Override
        public void beforeClear(DhApiCancelableEventParam<DhApiRenderParam> e) {
            DhTerrain dh = Shaders.dhTerrain();
            if (dh != null) {
                e.cancelEvent();
                FrameState s = Shaders.frameState();
                dh.clearDepth(depth(), s == null ? 0 : s.frameCounter);
                lastFbo = dh.scratch(depth(), colorTexture());
            }
        }
    }

    /** Before DH's translucent pass: dhDepthTex1 is DH's depth without its translucent LODs. */
    public final class BeforeDeferred extends DhApiBeforeDeferredRenderEvent {
        @Override
        public void beforeRender(DhApiCancelableEventParam<DhApiRenderParam> e) {
            DhTerrain dh = Shaders.dhTerrain();
            FrameState s = Shaders.frameState();
            if (unreadable) {
                e.cancelEvent();
            } else if (dh != null && s != null) {
                dh.copyDepth1(depth(), s.frameCounter);
                fromParam(e.value);
            }
        }
    }

    /** DH's own fog: the pack fogs the LODs in its deferred and composite passes. */
    public final class BeforeFog extends DhApiBeforeFogRenderEvent {
        @Override
        public void beforeRender(DhApiCancelableEventParam<DhApiBeforeFogRenderEvent.EventParam> e) {
            // The shared pass also supplies its own atmosphere. A pre-fogged LOD
            // would carry a bright ring into the blend even at full coverage.
            if (drawing() || (applyLinked && COMPOSITE && Shaders.optifineFrame() && ShaderTrials.enabled("shaders.dhBlend"))) {
                e.cancelEvent();
            }
        }
    }

    /** Keep DH's own depth out of the near scene. Borrow only the textures from this apply event. */
    public final class BeforeApply extends DhApiBeforeApplyShaderRenderEvent {
        @Override
        public void beforeRender(DhApiCancelableEventParam<DhApiRenderParam> e) {
            if (!Shaders.optifineFrame()) return;
            e.cancelEvent();
            if (drawing() || !COMPOSITE) return;
            Pipeline pipeline = Shaders.frame();
            if (pipeline == null) return;
            try {
                // No cached fallback here. A missing or reallocated texture must skip this frame.
                IDhApiRenderProxy rp = proxy();
                if (rp == null || !active()) return;
                DhApiResult<Integer> result = rp.getDhDepthTextureGlId();
                int depth = result != null && result.success && result.payload != null ? result.payload : 0;
                int color = colorTexture();
                // This pass's own projection converts DH depth to the same units as near terrain.
                fromParam(e.value);
                if (pipeline.acceptDistantTerrain(color, depth)) {
                    lodFrames++;
                } else if (!textureWarning) {
                    textureWarning = true;
                    Log.warn("Distant Horizons: no usable color/depth pair at apply, skipping this pass");
                }
            } catch (RuntimeException | LinkageError t) {
                if (!textureWarning) {
                    Log.warn("Distant Horizons: texture capture skipped: " + t);
                    textureWarning = true;
                }
            }
        }
    }
}
