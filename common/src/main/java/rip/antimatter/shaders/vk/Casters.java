package rip.antimatter.shaders.vk;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.frontend.FrontendGpuDevice;
import com.mojang.renderpearl.frontend.FrontendRenderPass;
import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.mixin.vk.DispatcherAccess;
import rip.antimatter.shaders.pack.PackInfo;
import rip.antimatter.shaders.pack.ShadowPick;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.util.Util;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;

import java.util.List;

/**
 * Entities, block entities and the player in the shadow map. What the player sees is written down for the world anyway:
 * the same vertices are drawn again for the light, which costs no posing. Only what is out of view (and the player in
 * first person) is written here, with buffers of its own.
 */
public final class Casters {
    /** The game's own things of this frame, set when the world's pass is about to begin (mixin/vk/CasterFrameMixin). */
    public static FeatureRenderDispatcher.PreparedFrame seen;

    private static StagedVertexBuffer buffer;
    private static SubmitNodeStorage storage;
    private static FeatureRenderDispatcher dispatcher;
    private static FeatureRenderDispatcher.PreparedFrame frame;
    /** Trouble with something out of view: from then on only what is in view casts. */
    private static boolean broken;
    static long unseen, frames;
    /** Entities that cast this frame, in view or not, and where in the map they are: a bit for each of 32 by 32 tiles, a row an int. */
    static int things;
    static final int TILES = 32;
    static final int[] tiles = new int[TILES];

    private Casters() {
    }

    static boolean any(PackInfo.Shadow s) {
        return s.on && (s.entities || blocks(s) || s.player);
    }

    /** Block entities cast: all of them or, with shadowLightBlockEntities only, the ones that give light. */
    static boolean blocks(PackInfo.Shadow s) {
        return s.blockEntities || s.lightBlockEntities;
    }

    /** Native packs: chooses who casts, some twenty times a second, before anything of the frame is noted down. */
    static void choose(PackInfo.Shadow about, ShadowPick<Entity> pick, ShadowPick<BlockEntity> blocks, double x, double y, double z) {
        long now = System.nanoTime();
        if (!pick.begin(now)) return;
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level != null) for (Entity e : level.entitiesForRendering()) {
            if (!casts(e, mc.player, about)) continue;
            double dx = e.getX() - x, dy = e.getY() - y, dz = e.getZ() - z;
            pick.offer(e, e.getId() + 1, dx * dx + dy * dy + dz * dz, Math.max(e.getBbWidth(), e.getBbHeight()), e == mc.player);
        }
        pick.end();
        if (!blocks.begin(now)) return;
        if (level != null) {
            int x0 = Mth.floor(x) >> 4, z0 = Mth.floor(z) >> 4, radius = PackInfo.Shadow.BLOCKS / 16 + 1;
            for (int cx = x0 - radius; cx <= x0 + radius; cx++) for (int cz = z0 - radius; cz <= z0 + radius; cz++) {
                LevelChunk chunk = level.getChunkSource().getChunk(cx, cz, false);
                if (chunk == null) continue;
                for (BlockEntity b : chunk.getBlockEntities().values()) {
                    BlockPos p = b.getBlockPos();
                    double dx = p.getX() + 0.5 - x, dy = p.getY() + 0.5 - y, dz = p.getZ() + 0.5 - z;
                    if (mc.getBlockEntityRenderDispatcher().getRenderer(b) != null) blocks.offer(b, p.asLong(), dx * dx + dy * dy + dz * dz, 1, false);
                }
            }
        }
        blocks.end();
    }

    private static boolean casts(Entity e, Entity player, PackInfo.Shadow s) {
        return (s.entities || s.player && e == player) && !e.isInvisible() && !e.isSpectator();
    }

    /** Notes down and writes what casts and is not in view. Before the world's pass opens, after the game's own things were written. */
    static void prepare(Renderer r) {
        done();
        if (buffer != null) buffer.endFrame();
        things = 0;
        java.util.Arrays.fill(tiles, 0);
        r.screens.shadow.shape.look();
        PackInfo.Shadow about = r.info.shadow;
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (!r.screens.shadow.on || level == null) return;
        r.screens.shadow.decide(level.getGameTime());
        if (!any(about) || broken) return;
        GameRenderer g = mc.gameRenderer;
        CameraRenderState camera = g.gameRenderState().levelRenderState.cameraRenderState;
        if (camera.isPanoramicMode) return;
        if (dispatcher == null) {
            buffer = new StagedVertexBuffer(() -> "Antimatter shadow casters", 1 << 16);
            storage = new SubmitNodeStorage();
            dispatcher = new FeatureRenderDispatcher(g.renderBuffers(), mc.getModelManager(), mc.getAtlasManager(), mc.font, g.gameRenderState());
            ((DispatcherAccess) dispatcher).antimatterShaders$buffer(buffer);
        }
        double cx = camera.pos.x, cy = camera.pos.y, cz = camera.pos.z, reach = about.entityReach();
        // The light's box: only what can be in the map. Five times as deep as it says, as packs squeeze the depth (ShadowMap.draw).
        Frustum light = new Frustum(new Matrix4f(r.state.shadowModelView), new Matrix4f().scaling(1, 1, about.fov > 0 ? 1 : 0.2f).mul(r.state.shadowProjection));
        light.prepare(cx, cy, cz);
        Frustum eye = camera.cullFrustum;
        Matrix4f both = r.state.shadowProjection.mul(r.state.shadowModelView, new Matrix4f());
        PoseStack poses = new PoseStack();
        Matrix4fStack view = RenderSystem.getModelViewStack();
        view.pushMatrix().identity().mul(camera.viewRotationMatrix); // as the game has it (the world's view is on it already); the pass takes it out again
        Tags.begin();
        int n = 0;
        try {
            var time = mc.getDeltaTracker();
            var ticks = level.tickRateManager();
            long fade = Util.toMillis(mc.options.chunkSectionFadeInTime().get());
            Entity viewer = g.mainCamera().entity();
            boolean detached = g.mainCamera().isDetached() || viewer instanceof LivingEntity l && l.isSleeping();
            if (about.entities || about.player) {
                EntityRenderDispatcher d = mc.getEntityRenderDispatcher();
                ShadowPick<Entity> pick = r.world.tags.pick;
                for (Entity e : pick != null ? pick.things() : about.entities ? level.entitiesForRendering() : List.<Entity>of(mc.player)) {
                    if (!casts(e, mc.player, about) || e.isRemoved()) continue;
                    double dx = e.getX() - cx, dz = e.getZ() - cz;
                    if (pick == null && dx * dx + dz * dz > reach * reach) continue;
                    AABB box = e.getBoundingBox().inflate(0.5);
                    if (!light.isVisible(box)) continue;
                    float partial = time.getGameTimeDeltaPartialTick(!ticks.isEntityFrozen(e));
                    things++;
                    if (pick != null && e == mc.player && r.state.firstPerson) self();
                    else mark(r.screens.shadow.shape, e, box, both, cx, cy, cz, partial);
                    // drawn with the world already: its vertices are used again
                    if (about.entities && (e != viewer || detached) && mc.levelExtractor.isEntityVisible(e, eye, cx, cy, cz, partial, fade)) continue;
                    EntityRenderState s = d.extractEntity(e, partial);
                    s.shadowPieces.clear();
                    s.nameTag = null;
                    d.submit(s, camera, s.x - cx, s.y - cy, s.z - cz, poses, storage);
                    n++;
                }
            }
            if (about.most > 0) n += chosenBlocks(r, mc, camera, light, eye, both, poses, time.getGameTimeDeltaPartialTick(false));
            else if (blocks(about) && (r.screens.shadow.due || r.screens.shadow.last())) n += blocks(mc, level, camera, light, eye, reach, poses, time.getGameTimeDeltaPartialTick(false), !about.blockEntities);
            frame = dispatcher.prepareFrame(storage);
        } catch (Throwable t) {
            Log.error("Shadows of what is out of view are off", t);
            broken = true;
            done();
        } finally {
            Tags.end();
            view.popMatrix();
        }
        unseen += n;
        frames++;
    }

    /** The place of their own that native packs keep for the player in first person (pack/NativeSun). */
    private static void self() {
        for (int y = TILES * 3 / 8; y < TILES * 5 / 8; y++) tiles[y] |= -1 << TILES * 7 / 8;
    }

    /** Notes the tiles of the map an entity can touch: its box and a good margin for what stands out of it. */
    private static void mark(ShadowShape shape, Entity e, AABB box, Matrix4f both, double cx, double cy, double cz, float partial) {
        if (e instanceof net.minecraft.world.entity.Display || e instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragon || e instanceof net.minecraft.world.entity.boss.enderdragon.EndCrystal
                || e instanceof net.minecraft.world.entity.monster.Guardian || box.getSize() > 24) {
            java.util.Arrays.fill(tiles, -1); // reaches as far as it likes
            return;
        }
        mark(shape, box, both, Mth.lerp(partial, e.xOld, e.getX()) - e.getX() - cx, Mth.lerp(partial, e.yOld, e.getY()) - e.getY() - cy, Mth.lerp(partial, e.zOld, e.getZ()) - e.getZ() - cz);
    }

    /** {@code mx} and so on: from the world to the camera. */
    private static void mark(ShadowShape shape, AABB box, Matrix4f both, double mx, double my, double mz) {
        float x0 = 2, y0 = 2, x1 = -2, y1 = -2;
        for (int i = 0; i < 8; i++) {
            float x = (float) (((i & 1) == 0 ? box.minX - 1.5 : box.maxX + 1.5) + mx), y = (float) (((i & 2) == 0 ? box.minY - 1.5 : box.maxY + 1.5) + my), z = (float) (((i & 4) == 0 ? box.minZ - 1.5 : box.maxZ + 1.5) + mz);
            float w = both.m03() * x + both.m13() * y + both.m23() * z + both.m33();
            float u = (both.m00() * x + both.m10() * y + both.m20() * z + both.m30()) / w, v = (both.m01() * x + both.m11() * y + both.m21() * z + both.m31()) / w;
            x0 = Math.min(x0, u);
            x1 = Math.max(x1, u);
            y0 = Math.min(y0, v);
            y1 = Math.max(y1, v);
        }
        shape.mark(tiles, x0, y0, x1, y1);
    }

    /** The chosen block entities. Those of the sections in view are in the game's frame, the others are written here. */
    private static int chosenBlocks(Renderer r, Minecraft mc, CameraRenderState camera, Frustum light, Frustum eye, Matrix4f both, PoseStack poses, float partial) {
        BlockEntityRenderDispatcher d = mc.getBlockEntityRenderDispatcher();
        double cx = camera.pos.x, cy = camera.pos.y, cz = camera.pos.z;
        int n = 0;
        for (BlockEntity b : r.world.tags.pickBlocks.things()) {
            BlockPos p = b.getBlockPos();
            AABB box = new AABB(p).inflate(0.5);
            if (b.isRemoved() || !light.isVisible(box)) continue;
            things++;
            mark(r.screens.shadow.shape, box, both, -cx, -cy, -cz);
            int sx = p.getX() & ~15, sy = p.getY() & ~15, sz = p.getZ() & ~15;
            if (eye.isVisible(new AABB(sx, sy, sz, sx + 16, sy + 16, sz + 16))) continue;
            BlockEntityRenderState s = d.tryExtractRenderState(b, partial, null, false);
            if (s == null) continue;
            poses.pushPose();
            poses.translate(p.getX() - cx, p.getY() - cy, p.getZ() - cz);
            d.submit(s, poses, storage, camera);
            poses.popPose();
            n++;
        }
        return n;
    }

    /** Block entities of the chunks around, near ones only: the farther ones are small in the map and there can be thousands. */
    private static int blocks(Minecraft mc, ClientLevel level, CameraRenderState camera, Frustum light, Frustum eye, double reach, PoseStack poses, float partial, boolean lit) {
        BlockEntityRenderDispatcher d = mc.getBlockEntityRenderDispatcher();
        double cx = camera.pos.x, cy = camera.pos.y, cz = camera.pos.z, r2 = Math.min(reach, 48) * Math.min(reach, 48);
        int n = 0, x0 = Mth.floor(cx) >> 4, z0 = Mth.floor(cz) >> 4, radius = (int) Math.ceil(Math.min(reach, 48) / 16);
        for (int x = x0 - radius; x <= x0 + radius; x++) for (int z = z0 - radius; z <= z0 + radius; z++) {
            LevelChunk chunk = level.getChunkSource().getChunk(x, z, false);
            if (chunk == null || chunk.getBlockEntities().isEmpty()) continue;
            for (BlockEntity b : chunk.getBlockEntities().values()) {
                BlockPos p = b.getBlockPos();
                double dx = p.getX() + 0.5 - cx, dz = p.getZ() + 0.5 - cz;
                if (dx * dx + dz * dz > r2) continue;
                AABB box = new AABB(p).inflate(1);
                // The game draws those of the sections in view: they are in its frame.
                int sx = p.getX() & ~15, sy = p.getY() & ~15, sz = p.getZ() & ~15;
                if (lit ? b.getBlockState().getLightEmission() == 0 : eye.isVisible(new AABB(sx, sy, sz, sx + 16, sy + 16, sz + 16))) continue;
                if (!light.isVisible(box)) continue;
                BlockEntityRenderState s = d.tryExtractRenderState(b, partial, null, false);
                if (s == null) continue;
                poses.pushPose();
                poses.translate(p.getX() - cx, p.getY() - cy, p.getZ() - cz);
                d.submit(s, poses, storage, camera);
                poses.popPose();
                n++;
            }
        }
        return n;
    }

    /** Draws casters into the shadow pass that is open. {@code which}: {@link World#LIGHT} and its kin. */
    static void draw(Renderer r, int which, int size) {
        int before = r.world.hand;
        r.world.hand = which;
        PackPass pass = new PackPass(r, r.commands, size, size, () -> "Shadow casters");
        var target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        RenderPass front = new FrontendRenderPass(pass, (FrontendGpuDevice) RenderSystem.getDevice(), RenderPassLayouts.COLOR_DEPTH, () -> {
        }, new RenderPass.RenderArea(0, 0, size, size), List.of(target.getColorTextureView(), target.getDepthTextureView()));
        RenderSystem.bindDefaultUniforms(front);
        PackInfo.Shadow s = r.info.shadow;
        if (seen != null && (s.entities || s.blockEntities && which != World.LIGHT_THINGS && which != World.LIGHT_DEPTH)) {
            if (!s.entities) r.world.hand = World.LIGHT_BLOCKS; // only the player casts, and it is in our own frame
            else if (!s.blockEntities && which == World.LIGHT) r.world.hand = World.LIGHT_THINGS; // the ones that give light are in our own
            seen.executeSolid(front);
            seen.executeTranslucent(front);
            r.world.hand = which;
        }
        if (frame != null) {
            frame.executeSolid(front);
            frame.executeTranslucent(front);
        }
        front.close();
        pass.free();
        r.world.hand = before;
    }

    /** The frame is over. */
    static void done() {
        if (frame == null) return;
        frame.close();
        frame = null;
    }

    static void close() {
        done();
        if (dispatcher != null) {
            dispatcher.close();
            buffer.close();
        }
        dispatcher = null;
        buffer = null;
        storage = null;
        broken = false;
    }
}
