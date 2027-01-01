package rip.antimatter.shaders.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexSorting;
import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.pack.PackInfo;
import rip.antimatter.shaders.pack.ShadowPick;
import rip.antimatter.shaders.pack.ShadowSweep;
import rip.antimatter.shaders.uniform.FrameState;
import rip.antimatter.api.ShaderBridge;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;
import org.joml.Vector3f;

import java.util.List;

/**
 * Entities and block entities in the shadow map (shadowEntities, shadowBlockEntities, shadowPlayer of shaders.properties;
 * on by default). Drawn after the opaque terrain of each map, through vanilla's own renderers with the shadow camera's
 * matrices: the entity render types' shaders are the pack's shadow_entities and shadow_block programs then ({@link Draw}
 * phase SHADOW), draws of other kinds (glints, eyes, name tags, leashes, entity blob shadows, lightning) are left out.
 *
 * <p>Map reuse stays: what casts in the shadow box is compared once per game tick (a hash of each caster's position,
 * rotations and pose); only a change draws the map again. Render thread only.
 */
public final class ShadowEntities {
    private final Pipeline p;
    boolean entities = true;
    boolean blockEntities = true;
    boolean player;
    private boolean any;
    /** Native packs: how many cast ({@link PackInfo.Shadow#most}), and who; 0: everybody in reach. */
    private int most;
    private ShadowPick<Entity> pick;
    private ShadowPick<BlockEntity> pickBlocks;
    private long checkedTick = Long.MIN_VALUE;
    private long now;
    private long drawnSignature = Long.MIN_VALUE;
    private final PoseStack pose = new PoseStack();
    private final Matrix4f savedProjection = new Matrix4f();
    // stats
    long drawnEntities;
    long drawnBlockEntities;
    int lastEntities, lastBlockEntities;

    ShadowEntities(Pipeline p) {
        this.p = p;
    }

    /** Debug: no entities or block entities in the shadow map. */
    private static final boolean OFF = Boolean.getBoolean("antimatter_shaders.noShadowCasters");

    void setup() {
        entities = !"false".equals(prop("shadowEntities"));
        blockEntities = !"false".equals(prop("shadowBlockEntities"));
        player = "true".equals(prop("shadowPlayer"));
        any = (entities || blockEntities || player) && !OFF;
        String number = prop("shadow.casters");
        most = number == null || !entities ? 0 : Integer.parseInt(number);
    }

    /** Chooses who casts, some twenty times a second. */
    private void choose(FrameState s) {
        if (pick == null) {
            PackInfo.Shadow about = new PackInfo.Shadow();
            about.most = most;
            about.distance = s.entityShadowDistance;
            pick = about.entityPick();
            pickBlocks = about.blockPick();
        }
        if (!pick.begin(System.nanoTime())) return;
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level != null) for (Entity e : level.entitiesForRendering()) {
            if (!casts(e, mc)) continue;
            double dx = e.getX() - s.camX, dy = e.getY() - s.camY, dz = e.getZ() - s.camZ;
            pick.offer(e, e.getId(), dx * dx + dy * dy + dz * dz, Math.max(e.getBbWidth(), e.getBbHeight()), e == mc.player);
        }
        pick.end();
        if (!pickBlocks.begin(System.nanoTime())) return;
        if (level != null && blockEntities) {
            int x0 = Mth.floor(s.camX) >> 4, z0 = Mth.floor(s.camZ) >> 4, radius = PackInfo.Shadow.BLOCKS / 16 + 1;
            for (int x = x0 - radius; x <= x0 + radius; x++) for (int z = z0 - radius; z <= z0 + radius; z++) {
                LevelChunk chunk = level.getChunkSource().getChunk(x, z, false);
                if (chunk == null) continue;
                for (BlockEntity b : chunk.getBlockEntities().values()) {
                    var pos = b.getBlockPos();
                    double dx = pos.getX() + 0.5 - s.camX, dy = pos.getY() + 0.5 - s.camY, dz = pos.getZ() + 0.5 - s.camZ;
                    if (Minecraft.getInstance().getBlockEntityRenderDispatcher().getRenderer(b) != null) pickBlocks.offer(b, pos.asLong(), dx * dx + dy * dy + dz * dz, 1, false);
                }
            }
        }
        pickBlocks.end();
    }

    /** Few are chosen to cast: they are always drawn over the land's map. */
    boolean chosen() {
        return most > 0;
    }

    // ---- what need not be drawn

    private final ShadowSweep sweep = new ShadowSweep();

    private boolean seen(FrameState s, AABB b) {
        return sweep.seen(b.minX - s.camX, b.minY - s.camY, b.minZ - s.camZ, b.maxX - s.camX, b.maxY - s.camY, b.maxZ - s.camZ);
    }

    private double[] stood = new double[4 * 64];
    private List<Entity> stoodWho = List.of();
    private List<BlockEntity> stoodBlocks = List.of();
    private double eyeX, eyeY, eyeZ;
    private final Vector3f eyeLook = new Vector3f();

    /** Notes where everybody is that casts in the map drawn now. */
    private void stand(FrameState s, float pt) {
        stoodWho = pick.things();
        stoodBlocks = pickBlocks.things();
        if (stood.length < stoodWho.size() * 4) stood = new double[stoodWho.size() * 4];
        int k = 0;
        for (Entity e : stoodWho) {
            stood[k++] = Mth.lerp(pt, e.xOld, e.getX());
            stood[k++] = Mth.lerp(pt, e.yOld, e.getY());
            stood[k++] = Mth.lerp(pt, e.zOld, e.getZ());
            stood[k++] = turned(e, pt);
        }
        eyeX = s.camX;
        eyeY = s.camY;
        eyeZ = s.camZ;
        eyeLook.set(s.look);
    }

    private static float turned(Entity e, float pt) {
        return e instanceof LivingEntity l ? Mth.rotLerp(pt, l.yBodyRotO, l.yBodyRot) : Mth.rotLerp(pt, e.yRotO, e.getYRot());
    }

    /** The same cast as in the last map with them, and none moved by more than a quarter of the map's finest points since. */
    boolean still(FrameState s) {
        if (most == 0 || pick.things() != stoodWho || pickBlocks.things() != stoodBlocks) return false;
        if (Math.abs(s.camX - eyeX) + Math.abs(s.camY - eyeY) + Math.abs(s.camZ - eyeZ) > 0.25 || s.look.dot(eyeLook) < 0.99995f) return false;
        Minecraft mc = Minecraft.getInstance();
        float pt = mc.getTimer().getGameTimeDeltaPartialTick(true);
        int k = 0;
        for (Entity e : stoodWho) {
            int at = k;
            k += 4;
            // in first person the player's place in the map goes with the eye
            if (s.firstPerson && e == mc.player) continue;
            if (Math.abs(Mth.lerp(pt, e.xOld, e.getX()) - stood[at]) > 0.01 || Math.abs(Mth.lerp(pt, e.yOld, e.getY()) - stood[at + 1]) > 0.01
                    || Math.abs(Mth.lerp(pt, e.zOld, e.getZ()) - stood[at + 2]) > 0.01 || Math.abs(Mth.wrapDegrees(turned(e, pt) - (float) stood[at + 3])) > 1) return false;
        }
        return true;
    }

    /** Something casts in this frame. */
    boolean present(FrameState s) {
        if (most == 0) return entities || blockEntities || playerCaster(s) != null;
        choose(s);
        return !pick.things().isEmpty() || !pickBlocks.things().isEmpty();
    }

    /** Nobody but the player can cast in this frame. */
    boolean onlyPlayer() {
        if (most == 0) return !entities && !blockEntities;
        return pickBlocks.things().isEmpty() && pick.things().size() == 1 && pick.things().get(0) == Minecraft.getInstance().player;
    }

    /** Entities or block entities cast in this pack. */
    boolean any() {
        return any;
    }

    String stats() {
        return any ? String.format(java.util.Locale.ROOT, "%d entities and %d block entities drawn into maps so far", drawnEntities, drawnBlockEntities) : "no casters";
    }

    String describe() {
        return any ? "casters" + (entities ? " entities" : player ? " player" : "") + (blockEntities ? " block entities" : "") : "no casters";
    }

    private String prop(String key) {
        String v = p.pack.props.get(key);
        return v == null ? null : v.trim();
    }

    /** Once per game tick: did anything that casts in the shadow box move, turn or change pose since the last map? */
    boolean changed(FrameState s, long tick) {
        if (!any || tick == checkedTick) {
            return false;
        }
        checkedTick = tick;
        now = signature(s);
        return now != drawnSignature;
    }

    /**
     * Whether an entity casts: invisible entities and spectators never do (the local player in spectator mode is
     * invisible too), as in the normal pass; the local player in a normal game mode by shadowEntities or shadowPlayer.
     */
    private boolean casts(Entity e, Minecraft mc) {
        if (!entities && (!player || e != mc.player)) return false;
        return !e.isInvisible() && !e.isSpectator();
    }

    /** The local player is the only possible caster on the player-only path. Check the same
     * tracked-entity lookup and shadow box as the all-entities pass, including during respawn.
     */
    Entity playerCaster(FrameState s) {
        Minecraft mc = Minecraft.getInstance();
        Entity e = mc.player;
        if (e == null || mc.level == null || mc.level.getEntity(e.getId()) != e || !casts(e, mc)) return null;
        double dx = e.getX() - s.camX;
        double dz = e.getZ() - s.camZ;
        return dx * dx + dz * dz <= (double) s.entityShadowDistance * s.entityShadowDistance ? e : null;
    }

    private long signature(FrameState s) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || !(entities || player)) {
            return 0;
        }
        double r2 = (double) s.entityShadowDistance * s.entityShadowDistance;
        long h = 1;
        for (Entity e : level.entitiesForRendering()) {
            if (!casts(e, mc)) {
                continue;
            }
            double dx = e.getX() - s.camX;
            double dz = e.getZ() - s.camZ;
            if (dx * dx + dz * dz > r2) {
                continue;
            }
            h = h * 31 + e.getId();
            h = h * 31 + Double.doubleToLongBits(e.getX());
            h = h * 31 + Double.doubleToLongBits(e.getY());
            h = h * 31 + Double.doubleToLongBits(e.getZ());
            h = h * 31 + Float.floatToIntBits(e.getYRot());
            h = h * 31 + Float.floatToIntBits(e.getXRot());
            h = h * 31 + e.getPose().ordinal();
            if (e instanceof LivingEntity le) {
                h = h * 31 + Float.floatToIntBits(le.yBodyRot);
                h = h * 31 + Float.floatToIntBits(le.yHeadRot);
                h = h * 31 + Float.floatToIntBits(le.walkAnimation.position());
                h = h * 31 + le.swingTime;
                h = h * 31 + le.hurtTime;
                h = h * 31 + le.deathTime;
            }
        }
        return h;
    }

    /** Draws the casters into the bound shadow framebuffer (after the opaque terrain of a map). */
    void draw(FrameState s) {
        draw(s, 0, 1);
    }

    /**
     * One part of the casters (a map spread over frames): every {@code parts}th entity from {@code part} on and the
     * block entities of every {@code parts}th chunk. Depth decides what is nearest, so the order of the parts and the
     * terrain does not matter.
     */
    void draw(FrameState s, int part, int parts) {
        draw(s, part, parts, true);
    }

    /** Only a cached caster map uses the tick signature. Live shadows redraw the casters every frame. */
    void drawLive(FrameState s) {
        draw(s, 0, 1, false);
    }

    private void draw(FrameState s, int part, int parts, boolean cached) {
        if (!any) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) {
            return;
        }
        if (cached && part == 0) {
            drawnSignature = checkedTick == level.getGameTime() ? now : signature(s);
        }
        EntityRenderDispatcher ed = mc.getEntityRenderDispatcher();
        BlockEntityRenderDispatcher bed = mc.getBlockEntityRenderDispatcher();
        MultiBufferSource.BufferSource buf = mc.renderBuffers().bufferSource();
        buf.endBatch(); // nothing of the world's frame is drawn under the shadow camera
        savedProjection.set(RenderSystem.getProjectionMatrix());
        VertexSorting sorting = RenderSystem.getVertexSorting();
        RenderSystem.setProjectionMatrix(s.shadowProjection, VertexSorting.ORTHOGRAPHIC_Z);
        Matrix4fStack mv = RenderSystem.getModelViewStack();
        mv.pushMatrix().set(s.shadowModelView);
        RenderSystem.applyModelViewMatrix();
        int prevPhase = Draw.phase;
        Draw.phase = Draw.SHADOW;
        Draw.topLevel();
        boolean hitBoxes = ed.shouldRenderHitBoxes();
        ed.setRenderShadow(false);
        ed.setRenderHitBoxes(false);
        float pt = mc.getTimer().getGameTimeDeltaPartialTick(true);
        double r2 = (double) s.entityShadowDistance * s.entityShadowDistance;
        try {
            if (most > 0) {
                choose(s);
                sweep.look(s.projection, s.modelView, s.shadowModelViewInv);
                stand(s, pt);
                lastEntities = lastBlockEntities = 0;
                if (part == 0) for (Entity e : pick.things()) {
                    if (e.isRemoved() || !casts(e, mc) || !e.noCulling && !seen(s, e.getBoundingBoxForCulling())) continue;
                    drawEntity(s, ed, buf, pt, e);
                    lastEntities++;
                }
            } else if (entities) {
                int n = 0;
                for (Entity e : level.entitiesForRendering()) {
                    if (!casts(e, mc)) {
                        continue;
                    }
                    double dx = e.getX() - s.camX;
                    double dz = e.getZ() - s.camZ;
                    if (dx * dx + dz * dz > r2 || n++ % parts != part) {
                        continue;
                    }
                    drawEntity(s, ed, buf, pt, e);
                }
            } else if (player && part == 0) {
                Entity e = playerCaster(s);
                if (e != null) drawEntity(s, ed, buf, pt, e);
            }
            ShaderBridge.crowdDraw(); // the mobs taken above, posed on several cores and drawn together
            if (most > 0) {
                if (part == 0) for (BlockEntity b : pickBlocks.things()) {
                    BlockEntityRenderer<BlockEntity> r = b.isRemoved() ? null : bed.getRenderer(b);
                    if (r == null || !r.shouldRenderOffScreen(b) && !seen(s, new AABB(b.getBlockPos()))) continue;
                    drawBlockEntity(s, level, bed, buf, pt, b, new Vec3(s.camX, s.camY, s.camZ));
                    lastBlockEntities++;
                }
            } else if (blockEntities) {
                drawBlockEntities(s, level, bed, buf, pt, part, parts);
            }
            Draw.topLevel();
            buf.endBatch();
        } catch (Throwable t) {
            Log.warn("shadow entities: " + t);
            any = false; // drawn without them from now on (the map stays valid)
        } finally {
            Draw.phase = prevPhase;
            Draw.topLevel();
            ed.setRenderShadow(mc.options.entityShadows().get());
            ed.setRenderHitBoxes(hitBoxes);
            mv.popMatrix();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.setProjectionMatrix(savedProjection, sorting);
        }
    }

    private void drawEntity(FrameState s, EntityRenderDispatcher ed, MultiBufferSource.BufferSource buf, float pt, Entity e) {
        double x = Mth.lerp(pt, e.xOld, e.getX()) - s.camX;
        double y = Mth.lerp(pt, e.yOld, e.getY()) - s.camY;
        double z = Mth.lerp(pt, e.zOld, e.getZ()) - s.camZ;
        float yaw = Mth.lerp(pt, e.yRotO, e.getYRot());
        Draw.topLevel();
        int light = ed.getPackedLightCoords(e, pt);
        if (!ShaderBridge.crowd(ed, e, x, y, z, yaw, pt, pose, buf, light)) ed.render(e, x, y, z, yaw, pt, pose, buf, light);
        drawnEntities++;
    }

    /**
     * Block entities of the chunks in the shadow box, through their renderers directly (Antimatter's replay of static
     * ones draws only in the player's pass).
     */
    private void drawBlockEntities(FrameState s, ClientLevel level, BlockEntityRenderDispatcher bed, MultiBufferSource.BufferSource buf, float pt,
                                   int part, int parts) {
        int radius = (int) Math.ceil(s.shadowDistance / 16f);
        int ccx = Mth.floor(s.camX) >> 4;
        int ccz = Mth.floor(s.camZ) >> 4;
        Vec3 cam = new Vec3(s.camX, s.camY, s.camZ);
        double r2 = (double) s.shadowDistance * s.shadowDistance;
        for (int cx = ccx - radius; cx <= ccx + radius; cx++) {
            for (int cz = ccz - radius; cz <= ccz + radius; cz++) {
                if (parts > 1 && Math.floorMod(cx + 3 * cz, parts) != part) {
                    continue;
                }
                LevelChunk chunk = level.getChunkSource().getChunk(cx, cz, false);
                if (chunk == null || chunk.getBlockEntities().isEmpty()) {
                    continue;
                }
                for (BlockEntity be : chunk.getBlockEntities().values()) {
                    var pos = be.getBlockPos();
                    double dx = pos.getX() + 0.5 - s.camX;
                    double dz = pos.getZ() + 0.5 - s.camZ;
                    if (dx * dx + dz * dz <= r2) drawBlockEntity(s, level, bed, buf, pt, be, cam);
                }
            }
        }
    }

    private void drawBlockEntity(FrameState s, ClientLevel level, BlockEntityRenderDispatcher bed, MultiBufferSource.BufferSource buf, float pt, BlockEntity be, Vec3 cam) {
        BlockEntityRenderer<BlockEntity> r = bed.getRenderer(be);
        if (r == null || !r.shouldRender(be, cam)) return;
        var pos = be.getBlockPos();
        pose.pushPose();
        pose.translate(pos.getX() - s.camX, pos.getY() - s.camY, pos.getZ() - s.camZ);
        Draw.topLevel();
        Draw.enter(p.blockEntityTag(be));
        try {
            r.render(be, pt, pose, buf, LevelRenderer.getLightColor(level, pos), OverlayTexture.NO_OVERLAY);
        } finally {
            Draw.exit();
            pose.popPose();
        }
        drawnBlockEntities++;
    }

    private static final it.unimi.dsi.fastutil.objects.Reference2ByteOpenHashMap<RenderType> CASTS = new it.unimi.dsi.fastutil.objects.Reference2ByteOpenHashMap<>();
    private static final it.unimi.dsi.fastutil.objects.Reference2ByteOpenHashMap<RenderType> BLOBS = new it.unimi.dsi.fastutil.objects.Reference2ByteOpenHashMap<>();

    /** Vanilla's round entity shadow under mobs (entity_shadow). */
    public static boolean blobShadow(RenderType type) {
        byte c = BLOBS.getOrDefault(type, (byte) 0);
        if (c == 0) {
            c = "entity_shadow".equals(((rip.antimatter.shaders.mixin.RenderStateShardAccessor) type).antimatterShaders$name()) ? (byte) 1 : (byte) 2;
            BLOBS.put(type, c);
        }
        return c == 1;
    }

    /** Render types that cast in the shadow pass: entity, item model and opaque chunk layer types (not glints, eyes, blob shadows, text). */
    public static boolean castsInShadow(RenderType type) {
        byte c = CASTS.getOrDefault(type, (byte) 0);
        if (c == 0) {
            String n = ((rip.antimatter.shaders.mixin.RenderStateShardAccessor) type).antimatterShaders$name();
            // chunk layers too: block models a renderer draws (Create's shafts and cogs, pistons, falling blocks)
            boolean yes = n.startsWith("entity_") && !n.equals("entity_shadow") && !n.startsWith("entity_glint")
                    || n.equals("item_entity_translucent_cull") || n.equals("armor_cutout_no_cull")
                    || n.equals("solid") || n.equals("cutout_mipped") || n.equals("cutout") || n.equals("tripwire");
            c = yes ? (byte) 1 : (byte) 2;
            CASTS.put(type, c);
        }
        return c == 1;
    }
}
