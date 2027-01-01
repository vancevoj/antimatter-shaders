package rip.antimatter.shaders.compat.dh;

import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.enums.config.EDhApiDepthDirection;
import com.seibel.distanthorizons.api.enums.config.EDhApiDepthRange;
import com.seibel.distanthorizons.api.enums.config.EDhApiRenderingApi;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiRendererMode;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiTerrainRenderPass;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiTerrainVertexFormat;
import com.seibel.distanthorizons.api.interfaces.config.IDhApiConfig;
import com.seibel.distanthorizons.api.interfaces.render.IDhApiRenderProxy;
import com.seibel.distanthorizons.api.interfaces.render.IDhApiRenderableBoxGroup;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.AbstractDhApiRenderDefinition;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiAntiAliasRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiBlockTextureAtlas;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiDebugWireframeRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiFarFadeRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiFogRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiGenericRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiMetaRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiSsaoRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiTerrainRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiTestTriangleRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiVanillaFadeRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiGenericObjectVertexBufferContainer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiTerrainBufferContainer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiTerrainContainerUniformBufferWrapper;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiVertexBufferWrapper;
import com.seibel.distanthorizons.api.interfaces.world.IDhApiLevelWrapper;
import com.seibel.distanthorizons.api.methods.events.DhApiEventRegister;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiLevelLoadEvent;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiLevelUnloadEvent;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiEventParam;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;
import com.seibel.distanthorizons.api.objects.DhApiResult;
import com.seibel.distanthorizons.api.objects.math.DhApiMat4f;
import com.seibel.distanthorizons.api.objects.math.DhApiVec3i;
import com.seibel.distanthorizons.api.objects.render.DhApiRenderableBox;
import com.seibel.distanthorizons.api.objects.render.IDebugBox;
import com.seibel.distanthorizons.api.objects.util.IDhApiReadOnlyList;
import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.compat.DistantHorizons;
import rip.antimatter.shaders.uniform.FrameState;
import rip.antimatter.shaders.vk.Distance;
import rip.antimatter.shaders.vk.Renderer;
import net.minecraft.client.Minecraft;
import org.joml.Matrix4f;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Distant Horizons through its published API alone. While a pack with programs for distant land draws, that mod gets a
 * renderer of ours: it goes on choosing, building and sorting its meshes, but they come to {@link Distance}. It draws
 * when we say so and not by itself; with a pack that has no such programs it does not draw at all, as with Iris. When the
 * game draws again it has its own renderer back.
 */
public final class DhLink implements DistantHorizons.Link {
    private static final String WHO = "Antimatter Shaders";
    /** The API this was written for (Distant Horizons 3.5): renderers can be given to it since 7.4. */
    private static final int MAJOR = 7, MINOR = 4;

    /** Its own way into the game's frame is shut. */
    private boolean silent, deferred;
    /** Our renderer was handed over; done says from when on it is really there. */
    private boolean given;
    private CompletableFuture<DhApiResult<String>> change;
    private float far;
    /** The worlds it has open. */
    private final Set<IDhApiLevelWrapper> levels = ConcurrentHashMap.newKeySet();
    private volatile IDhApiLevelWrapper wrapper;
    private final DhApiMat4f view = new DhApiMat4f(), projection = new DhApiMat4f();
    private final Definition definition = new Definition();
    private boolean told;

    public DhLink() {
        int major = DhApi.getApiMajorVersion(), minor = DhApi.getApiMinorVersion();
        if (major != MAJOR || minor < MINOR) throw new IllegalStateException("version " + DhApi.getModVersion() + " (API " + major + "." + minor + ") is not one this add-on knows");
        if (definition.getTerrainVertexFormat() != EDhApiTerrainVertexFormat.POS_META_COLOR_MATERIAL_NORMAL_TEXTURE) throw new IllegalStateException("its vertices are not the ones this add-on knows");
        // the only way to its idea of the player's world: the proxy for worlds names the server's alone
        DhApiEventRegister.on(DhApiLevelLoadEvent.class, new Opened());
        DhApiEventRegister.on(DhApiLevelUnloadEvent.class, new Closed());
    }

    private final class Opened extends DhApiLevelLoadEvent {
        @Override
        public void onLevelLoad(DhApiEventParam<EventParam> e) {
            levels.add(e.value.levelWrapper);
        }
    }

    private final class Closed extends DhApiLevelUnloadEvent {
        @Override
        public void onLevelUnload(DhApiEventParam<EventParam> e) {
            levels.remove(e.value.levelWrapper);
            wrapper = null;
        }
    }

    @Override
    public boolean active() {
        IDhApiRenderProxy p = DhApi.Delayed.renderProxy;
        IDhApiConfig c = DhApi.Delayed.configs;
        if (p == null || c == null || !Boolean.TRUE.equals(c.graphics().renderingEnabled().getValue()) || c.graphics().renderingMode().getValue() != EDhApiRendererMode.DEFAULT) return false;
        return given || p.getRenderingApi() == EDhApiRenderingApi.VULKAN;
    }

    @Override
    public void packFrame(FrameState s, float partialTick, boolean told, boolean programs) {
        IDhApiRenderProxy p = DhApi.Delayed.renderProxy;
        IDhApiConfig c = DhApi.Delayed.configs;
        if (p == null || c == null) return;
        if (!silent) {
            silent = true;
            deferred = p.getDeferTransparentRendering();
            p.setUseDhRenderInjections(false);
            p.setDeferTransparentRendering(true);
        }
        if (given != programs) hand(p, programs);
        if (!told) return;
        Integer chunks = c.graphics().chunkRenderDistance().getValue();
        s.dhRenderDistance = chunks == null ? (int) s.far : chunks * 16;
        float near = p.getNearClipPlaneDistanceInBlocks(partialTick);
        s.dhNear = near > 0 ? near : 0.05f;
        s.dhFar = far > s.dhNear ? far : Math.max(s.dhRenderDistance * 1.6f, s.far * 2); // until it has drawn once
        s.dhProjection.m22((s.dhFar + s.dhNear) / (s.dhNear - s.dhFar)).m32(2 * s.dhFar * s.dhNear / (s.dhNear - s.dhFar)).invert(s.dhProjectionInv);
    }

    private void hand(IDhApiRenderProxy p, boolean ours) {
        given = ours;
        change = ours ? p.setRenderDefinitionOverrideAsync(definition, WHO) : p.clearRenderDefinitionOverrideAsync();
    }

    @Override
    public void gameFrame() {
        if (!silent) return;
        IDhApiRenderProxy p = DhApi.Delayed.renderProxy;
        if (given) hand(p, false);
        if (!change()) return; // it still has our renderer, which draws nothing now
        silent = false;
        p.setDeferTransparentRendering(deferred);
        p.setUseDhRenderInjections(true);
    }

    /** What was asked last has happened. */
    private boolean change() {
        if (change == null) return true;
        if (!change.isDone()) return false;
        DhApiResult<String> r = change.join();
        change = null;
        if (!r.success) throw new IllegalStateException("it " + (given ? "does not take another renderer: " : "keeps our renderer: ") + r.message);
        return true;
    }

    @Override
    public void draw(boolean blended, float partialTick) {
        if (!given || !change()) return;
        IDhApiLevelWrapper l = level();
        if (l == null) return;
        matrix(Renderer.VIEW, view);
        matrix(Renderer.CLEAN, projection);
        DhApi.Delayed.renderProxy.renderLodPass(view, projection, partialTick, l, blended);
    }

    /** Its fields are named row, then column. */
    private static void matrix(Matrix4f m, DhApiMat4f to) {
        to.m00 = m.m00();
        to.m01 = m.m10();
        to.m02 = m.m20();
        to.m03 = m.m30();
        to.m10 = m.m01();
        to.m11 = m.m11();
        to.m12 = m.m21();
        to.m13 = m.m31();
        to.m20 = m.m02();
        to.m21 = m.m12();
        to.m22 = m.m22();
        to.m23 = m.m32();
        to.m30 = m.m03();
        to.m31 = m.m13();
        to.m32 = m.m23();
        to.m33 = m.m33();
    }

    /** What it calls the world the player is in: on a server the one it opened for it, in a world of one's own the server's. */
    private IDhApiLevelWrapper level() {
        Object here = Minecraft.getInstance().level;
        IDhApiLevelWrapper last = wrapper;
        if (last != null && last.getWrappedMcObject() == here) return last;
        for (IDhApiLevelWrapper w : levels) if (w.getWrappedMcObject() == here) return wrapper = w;
        return Minecraft.getInstance().hasSingleplayerServer() && DhApi.Delayed.worldProxy.worldLoaded() ? DhApi.Delayed.worldProxy.getSinglePlayerLevel() : null;
    }

    // ---------------------------------------------------------------- our renderer

    private void terrain(DhApiRenderParam p, EDhApiTerrainRenderPass pass, IDhApiReadOnlyList<? extends IDhApiTerrainBufferContainer> all) {
        far = p.farClipPlane;
        Distance d = Distance.now();
        int n = all.size();
        if (d == null || n == 0) return;
        d.begin();
        if (!d.open()) return;
        for (int i = 0; i < n; i++) {
            IDhApiTerrainBufferContainer c = all.get(i);
            IDhApiVertexBufferWrapper[] meshes = switch (pass) {
                case OPAQUE -> c.getVboOpaqueWrappers();
                case OPAQUE_WITHOUT_SSAO -> c.getVboWithoutSsaoWrappers();
                case TRANSPARENT -> c.getVboTransparentWrappers();
            };
            if (meshes == null || meshes.length == 0) continue;
            DhApiVec3i at = c.getMinCornerBlockPos();
            d.at(at.x, at.y, at.z);
            for (IDhApiVertexBufferWrapper m : meshes) if (m instanceof Mesh x) d.mesh(x.mesh);
        }
        d.done();
        if (!told) {
            told = true;
            Log.info(String.format(java.util.Locale.ROOT, "Distant Horizons %s: its land goes through the pack, %d parts, near %.1f, far %.0f", DhApi.getModVersion(), n, p.nearClipPlane, p.farClipPlane));
        }
    }

    private static final class Mesh implements IDhApiVertexBufferWrapper {
        final Distance.Mesh mesh = new Distance.Mesh();

        @Override
        public void uploadVertexBuffer(ByteBuffer data, int vertices) {
            mesh.upload(data, vertices);
        }

        @Override
        public void uploadIndexBuffer(ByteBuffer data, int count) {
            // quads: one list of corners does for all
        }

        @Override
        public int getVertexCount() {
            return mesh.vertices();
        }

        @Override
        public void close() {
            mesh.close();
        }
    }

    /** The place of a mesh goes along with its draw. */
    private static final IDhApiTerrainContainerUniformBufferWrapper NOTHING = new IDhApiTerrainContainerUniformBufferWrapper() {
        @Override
        public void tryUpload(IDhApiTerrainBufferContainer c) {
        }

        @Override
        public void close() {
        }
    };

    /** Boxes (beams, clouds, whatever other mods add): packs have no program for them here. */
    private static final class Boxes implements IDhApiGenericObjectVertexBufferContainer {
        private volatile EState state = EState.NEW;

        @Override
        public void uploadDataToGpu() {
            state = EState.RENDER;
        }

        @Override
        public void updateCpuSideVertexData(List<DhApiRenderableBox> boxes) {
            state = EState.READY_FOR_GPU_UPLOAD;
        }

        @Override
        public EState getState() {
            return state;
        }

        @Override
        public void setState(EState s) {
            state = s;
        }

        @Override
        public void close() {
        }
    }

    private final class Definition extends AbstractDhApiRenderDefinition {
        private final IDhApiMetaRenderer meta = new IDhApiMetaRenderer() {
            @Override
            public void runRenderPassSetup(DhApiRenderParam p) {
            }

            @Override
            public void runRenderPassCleanup(DhApiRenderParam p) {
            }

            @Override
            public void copyToMcTexture(DhApiRenderParam p) {
            }

            @Override
            public void clearDhDepthAndColorTextures(DhApiRenderParam p) {
            }
        };
        private final IDhApiGenericRenderer boxes = new IDhApiGenericRenderer() {
            @Override
            public void preRender(DhApiRenderParam p) {
            }

            @Override
            public void render(DhApiRenderParam p, IDhApiRenderableBoxGroup g) {
            }

            @Override
            public void postRender(DhApiRenderParam p) {
            }

            @Override
            public void close() {
            }
        };
        private final IDhApiDebugWireframeRenderer wires = new IDhApiDebugWireframeRenderer() {
            @Override
            public void beginRenderBatch(DhApiRenderParam p) {
            }

            @Override
            public void renderBox(IDebugBox b) {
            }

            @Override
            public void endRenderBatch(DhApiRenderParam p) {
            }
        };
        /** The pictures of blocks for its nearest land; the packs' programs work with colours. */
        private final IDhApiBlockTextureAtlas atlas = new IDhApiBlockTextureAtlas() {
            @Override
            public void writeToTexture(ByteBuffer data, int x, int y, int w, int h) {
            }

            @Override
            public void tryCreateOrResize(int w, int h) {
            }

            @Override
            public void beforeWriteToTexture() {
            }

            @Override
            public void afterWriteToTexture() {
            }
        };

        @Override
        public String getName() {
            return WHO;
        }

        @Override
        public EDhApiDepthDirection getDepthDirection() {
            return EDhApiDepthDirection.FORWARD_Z;
        }

        @Override
        public EDhApiDepthRange getDepthRange() {
            return EDhApiDepthRange.NEG_ONE_TO_POS_ONE;
        }

        @Override
        public EDhApiRenderingApi getRenderApi() {
            return EDhApiRenderingApi.VULKAN;
        }

        @Override
        public boolean isNativeRenderer() {
            return true;
        }

        @Override
        public IDhApiMetaRenderer getMetaRenderer() {
            return meta;
        }

        @Override
        public IDhApiTerrainRenderer getTerrainRenderer() {
            return DhLink.this::terrain;
        }

        // shade, fog and soft edges are the pack's
        @Override
        public IDhApiSsaoRenderer getSsaoRenderer() {
            return p -> { };
        }

        @Override
        public IDhApiFogRenderer getFogRenderer() {
            return (p, f) -> { };
        }

        @Override
        public IDhApiFarFadeRenderer getFarFadeRenderer() {
            return p -> { };
        }

        @Override
        public IDhApiAntiAliasRenderer getAntiAliasRenderer() {
            return p -> { };
        }

        @Override
        public IDhApiVanillaFadeRenderer getVanillaFadeRenderer() {
            return p -> { };
        }

        @Override
        public IDhApiTestTriangleRenderer getTestTriangleRenderer() {
            return p -> { };
        }

        @Override
        public IDhApiDebugWireframeRenderer getDebugWireframeRenderer() {
            return wires;
        }

        @Override
        public IDhApiGenericRenderer getGenericRenderer() {
            return boxes;
        }

        @Override
        public IDhApiBlockTextureAtlas getTextureAtlasWrapper() {
            return atlas;
        }

        @Override
        public IDhApiVertexBufferWrapper createVboWrapper(String name) {
            return new Mesh();
        }

        @Override
        public IDhApiTerrainContainerUniformBufferWrapper createLodContainerUniformWrapper() {
            return NOTHING;
        }

        @Override
        public IDhApiGenericObjectVertexBufferContainer createGenericObjectVboContainer() {
            return new Boxes();
        }
    }
}
