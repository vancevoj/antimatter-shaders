package rip.antimatter.shaders.render;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;

/**
 * The vanilla render paths a gbuffers program takes over. A role is one program in one vertex format (a shader instance
 * binds its attributes by its format, so the format must be the one of the vanilla shader it stands in for). Roles that
 * resolve to the same program, format and alpha test share one instance: one compile, one GL program, no program
 * switch between them (all entity render types draw with one program).
 */
public final class Roles {
    /** A role: program to resolve (fallbacks follow), vertex format, chunk-relative positions, alpha reference, stage. */
    public record Role(String name, String program, VertexFormat format, boolean terrain, float alphaRef, int stage) {
    }

    // MC_RENDER_STAGE_* values (ShaderPack.standardMacros order)
    public static final int ST_NONE = 0;
    public static final int ST_SKY = 1;
    public static final int ST_SUNSET = 2;
    public static final int ST_CUSTOM_SKY = 3;
    public static final int ST_SUN = 4;
    public static final int ST_MOON = 5;
    public static final int ST_STARS = 6;
    public static final int ST_VOID = 7;
    public static final int ST_TERRAIN_SOLID = 8;
    public static final int ST_TERRAIN_CUTOUT_MIPPED = 9;
    public static final int ST_TERRAIN_CUTOUT = 10;
    public static final int ST_ENTITIES = 11;
    public static final int ST_BLOCK_ENTITIES = 12;
    public static final int ST_DESTROY = 13;
    public static final int ST_OUTLINE = 14;
    public static final int ST_HAND_SOLID = 16;
    public static final int ST_TERRAIN_TRANSLUCENT = 17;
    public static final int ST_TRIPWIRE = 18;
    public static final int ST_PARTICLES = 19;
    public static final int ST_CLOUDS = 20;
    public static final int ST_RAIN_SNOW = 21;
    public static final int ST_HAND_TRANSLUCENT = 23;

    public static final int SOLID = 0;
    public static final int CUTOUT_MIPPED = 1;
    public static final int CUTOUT = 2;
    public static final int TRANSLUCENT = 3;
    public static final int TRIPWIRE = 4;
    public static final int ENTITIES = 5;
    public static final int ENTITIES_TRANSLUCENT = 6;
    public static final int ENTITIES_GLOWING = 7;
    public static final int BLOCK = 8;
    public static final int BLOCK_TRANSLUCENT = 9;
    public static final int HAND = 10;
    public static final int HAND_WATER = 11;
    public static final int EYES = 12;
    public static final int ENTITY_SHADOW = 13;
    public static final int GLINT = 14;
    public static final int BEACON = 15;
    public static final int LIGHTNING = 16;
    public static final int DAMAGED = 17;
    public static final int PARTICLES = 18;
    public static final int PARTICLES_TRANSLUCENT = 19;
    public static final int WEATHER = 20;
    public static final int CLOUDS = 21;
    public static final int SKY = 22;
    public static final int SKY_COLOR = 23;
    public static final int SKY_TEX = 24;
    public static final int SKY_TEX_COLOR = 25;
    public static final int END_PORTAL = 26;
    /** Shadow pass: entities and block entities (the shadow side draws them, see ShadowEntities). */
    public static final int SHADOW_ENTITIES = 27;
    public static final int SHADOW_BLOCK = 28;
    /**
     * Chunk layer render types (solid, cutout, translucent: the block vertex format) drawn by a block entity renderer
     * (Create's shafts, cogs and belts with Flywheel off, moving pistons), an entity (falling blocks) or the hand (held
     * items whose renderer draws block models): that thing's program, not the terrain's.
     */
    public static final int BLOCK_LAYER = 29;
    public static final int BLOCK_LAYER_TRANSLUCENT = 30;
    public static final int ENTITIES_LAYER = 31;
    public static final int ENTITIES_LAYER_TRANSLUCENT = 32;
    public static final int HAND_LAYER = 33;
    public static final int HAND_WATER_LAYER = 34;
    public static final int SHADOW_BLOCK_LAYER = 35;
    public static final int SHADOW_ENTITIES_LAYER = 36;
    /** The outline of the block one looks at, leads, fishing lines, the boxes of F3+B: every corner lies on its line and is moved aside on the screen. */
    public static final int LINES = 37;
    public static final int COUNT = 38;

    /** No alpha test in the program: the per-draw reference decides (see {@code PackInstance}). */
    static final float PER_DRAW = Float.NaN;

    public static final Role[] ALL = new Role[COUNT];

    private static void r(int id, String name, String program, VertexFormat format, boolean terrain, float alpha, int stage) {
        ALL[id] = new Role(name, program, format, terrain, alpha, stage);
    }

    static {
        VertexFormat block = DefaultVertexFormat.BLOCK;
        VertexFormat entity = DefaultVertexFormat.NEW_ENTITY;
        r(SOLID, "solid", "gbuffers_terrain_solid", block, true, -1f, ST_TERRAIN_SOLID);
        r(CUTOUT_MIPPED, "cutout_mipped", "gbuffers_terrain_cutout", block, true, 0.5f, ST_TERRAIN_CUTOUT_MIPPED);
        r(CUTOUT, "cutout", "gbuffers_terrain_cutout", block, true, 0.1f, ST_TERRAIN_CUTOUT);
        r(TRANSLUCENT, "translucent", "gbuffers_water", block, true, -1f, ST_TERRAIN_TRANSLUCENT);
        r(TRIPWIRE, "tripwire", "gbuffers_terrain_cutout", block, true, 0.1f, ST_TRIPWIRE);
        r(ENTITIES, "entities", "gbuffers_entities", entity, false, PER_DRAW, ST_ENTITIES);
        r(ENTITIES_TRANSLUCENT, "entities_translucent", "gbuffers_entities_translucent", entity, false, PER_DRAW, ST_ENTITIES);
        r(ENTITIES_GLOWING, "entities_glowing", "gbuffers_entities_glowing", entity, false, PER_DRAW, ST_ENTITIES);
        r(BLOCK, "block", "gbuffers_block", entity, false, PER_DRAW, ST_BLOCK_ENTITIES);
        r(BLOCK_TRANSLUCENT, "block_translucent", "gbuffers_block_translucent", entity, false, PER_DRAW, ST_BLOCK_ENTITIES);
        r(HAND, "hand", "gbuffers_hand", entity, false, PER_DRAW, ST_HAND_SOLID);
        r(HAND_WATER, "hand_water", "gbuffers_hand_water", entity, false, PER_DRAW, ST_HAND_TRANSLUCENT);
        r(EYES, "eyes", "gbuffers_spidereyes", entity, false, PER_DRAW, ST_ENTITIES);
        r(ENTITY_SHADOW, "entity_shadow", "gbuffers_textured_lit", entity, false, PER_DRAW, ST_ENTITIES);
        r(GLINT, "glint", "gbuffers_armor_glint", DefaultVertexFormat.POSITION_TEX, false, PER_DRAW, ST_ENTITIES);
        r(BEACON, "beacon", "gbuffers_beaconbeam", block, false, PER_DRAW, ST_BLOCK_ENTITIES);
        r(LIGHTNING, "lightning", "gbuffers_lightning", DefaultVertexFormat.POSITION_COLOR, false, PER_DRAW, ST_ENTITIES);
        r(DAMAGED, "damaged", "gbuffers_damagedblock", block, false, PER_DRAW, ST_DESTROY);
        r(PARTICLES, "particles", "gbuffers_particles", DefaultVertexFormat.PARTICLE, false, PER_DRAW, ST_PARTICLES);
        r(PARTICLES_TRANSLUCENT, "particles_translucent", "gbuffers_particles_translucent", DefaultVertexFormat.PARTICLE, false, PER_DRAW, ST_PARTICLES);
        r(WEATHER, "weather", "gbuffers_weather", DefaultVertexFormat.PARTICLE, false, PER_DRAW, ST_RAIN_SNOW);
        r(CLOUDS, "clouds", "gbuffers_clouds", DefaultVertexFormat.POSITION_TEX_COLOR_NORMAL, false, PER_DRAW, ST_CLOUDS);
        r(SKY, "sky", "gbuffers_skybasic", DefaultVertexFormat.POSITION, false, PER_DRAW, ST_SKY);
        r(SKY_COLOR, "sky_color", "gbuffers_skybasic", DefaultVertexFormat.POSITION_COLOR, false, PER_DRAW, ST_SUNSET);
        r(SKY_TEX, "sky_tex", "gbuffers_skytextured", DefaultVertexFormat.POSITION_TEX, false, PER_DRAW, ST_SUN);
        r(SKY_TEX_COLOR, "sky_tex_color", "gbuffers_skytextured", DefaultVertexFormat.POSITION_TEX_COLOR, false, PER_DRAW, ST_CUSTOM_SKY);
        r(END_PORTAL, "end_portal", "gbuffers_block", DefaultVertexFormat.POSITION, false, PER_DRAW, ST_BLOCK_ENTITIES);
        r(SHADOW_ENTITIES, "shadow_entities", "shadow_entities", entity, false, PER_DRAW, ST_ENTITIES);
        r(SHADOW_BLOCK, "shadow_block", "shadow_block", entity, false, PER_DRAW, ST_BLOCK_ENTITIES);
        r(BLOCK_LAYER, "block_layer", "gbuffers_block", block, false, PER_DRAW, ST_BLOCK_ENTITIES);
        r(BLOCK_LAYER_TRANSLUCENT, "block_layer_translucent", "gbuffers_block_translucent", block, false, PER_DRAW, ST_BLOCK_ENTITIES);
        r(ENTITIES_LAYER, "entities_layer", "gbuffers_entities", block, false, PER_DRAW, ST_ENTITIES);
        r(ENTITIES_LAYER_TRANSLUCENT, "entities_layer_translucent", "gbuffers_entities_translucent", block, false, PER_DRAW, ST_ENTITIES);
        r(HAND_LAYER, "hand_layer", "gbuffers_hand", block, false, PER_DRAW, ST_HAND_SOLID);
        r(HAND_WATER_LAYER, "hand_water_layer", "gbuffers_hand_water", block, false, PER_DRAW, ST_HAND_TRANSLUCENT);
        r(SHADOW_BLOCK_LAYER, "shadow_block_layer", "shadow_block", block, false, PER_DRAW, ST_BLOCK_ENTITIES);
        r(LINES, "lines", "gbuffers_line", DefaultVertexFormat.POSITION_COLOR_NORMAL, false, PER_DRAW, ST_OUTLINE);
        r(SHADOW_ENTITIES_LAYER, "shadow_entities_layer", "shadow_entities", block, false, PER_DRAW, ST_ENTITIES);
    }

    // shader getter families (GameRendererGbuffersMixin): which vanilla shader is asked for
    public static final int F_ENTITY = 0;
    public static final int F_EYES = 1;
    public static final int F_ENTITY_SHADOW = 2;
    public static final int F_GLINT = 3;
    public static final int F_BEACON = 4;
    public static final int F_LIGHTNING = 5;
    public static final int F_CRUMBLING = 6;
    public static final int F_PARTICLE = 7;
    public static final int F_CLOUDS = 8;
    public static final int F_POSITION = 9;
    public static final int F_POSITION_COLOR = 10;
    public static final int F_POSITION_TEX = 11;
    public static final int F_POSITION_TEX_COLOR = 12;
    public static final int F_END_PORTAL = 13;
    public static final int F_LINES = 14;

    /** A shadow pass role (Kind.SHADOW, drawn into the shadow framebuffers). */
    public static boolean shadow(int role) {
        return role == SHADOW_ENTITIES || role == SHADOW_BLOCK || role == SHADOW_BLOCK_LAYER || role == SHADOW_ENTITIES_LAYER;
    }

    /** Vanilla's alpha test reference of a chunk layer role (solid none, cutout mipped 0.5, cutout and tripwire 0.1). */
    public static float layerAlpha(int layerRole) {
        return switch (layerRole) {
            case CUTOUT_MIPPED -> 0.5f;
            case CUTOUT, TRIPWIRE -> 0.1f;
            default -> -1f;
        };
    }

    /** The role of a terrain layer name ("solid", ...), or -1. */
    public static int byName(String name) {
        for (int i = 0; i < COUNT; i++) {
            if (ALL[i].name.equals(name)) {
                return i;
            }
        }
        return -1;
    }

    private Roles() {
    }
}
