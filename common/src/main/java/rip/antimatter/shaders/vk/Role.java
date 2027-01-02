package rip.antimatter.shaders.vk;

/** Which pack program draws a kind of geometry, and what the game would have done. Names are the pack's; fallbacks are the pack side's. */
enum Role {
    LAND_SOLID("gbuffers_terrain_solid", 8, false), LAND_CUTOUT("gbuffers_terrain_cutout", 8, false), LAND_TRANSLUCENT("gbuffers_water", 17, true),
    ENTITIES("gbuffers_entities", 11, false), ENTITIES_TRANSLUCENT("gbuffers_entities_translucent", 11, true), ENTITIES_GLOWING("gbuffers_entities_glowing", 11, false),
    BLOCK("gbuffers_block", 12, false), BLOCK_TRANSLUCENT("gbuffers_block_translucent", 12, true),
    HAND("gbuffers_hand", 16, false), HAND_WATER("gbuffers_hand_water", 23, true),
    EYES("gbuffers_spidereyes", 11, true), ENTITY_SHADOW("gbuffers_textured_lit", 11, true), GLINT("gbuffers_armor_glint", 11, true), BEACON("gbuffers_beaconbeam", 12, true),
    LIGHTNING("gbuffers_lightning", 11, true), DAMAGED("gbuffers_damagedblock", 13, true), LINES("gbuffers_line", 14, true), BASIC("gbuffers_basic", 15, true), TEXT("gbuffers_entities_translucent", 11, true),
    PARTICLES("gbuffers_particles", 19, false), PARTICLES_TRANSLUCENT("gbuffers_particles_translucent", 19, true), WEATHER("gbuffers_weather", 21, true), CLOUDS("gbuffers_clouds", 20, true),
    SKY("gbuffers_skybasic", 1, false), SKY_TEXTURED("gbuffers_skytextured", 4, false), BORDER("gbuffers_textured", 22, true),
    /** Land behind the game's own ({@link Distance}). */
    FAR_SOLID("dh_terrain", 8, false), FAR_BLENDED("dh_water", 17, true),
    SHADOW_SOLID("shadow_solid", 8, false), SHADOW_CUTOUT("shadow_cutout", 8, false), SHADOW_WATER("shadow_water", 17, true), SHADOW_ENTITIES("shadow_entities", 11, false), SHADOW_BLOCK("shadow_block", 12, false);

    final String program;
    /** MC_RENDER_STAGE_*. Land with holes is "solid" like the rest: this game draws both in one go, and packs made for it only ask for solid and translucent (Iris says the same). */
    final int stage;
    /** Drawn after the deferred passes. */
    final boolean late;

    Role(String program, int stage, boolean late) {
        this.program = program;
        this.stage = stage;
        this.late = late;
    }

    boolean shadow() {
        return ordinal() >= SHADOW_SOLID.ordinal();
    }

    boolean far() {
        return this == FAR_SOLID || this == FAR_BLENDED;
    }

    boolean land() {
        return this == LAND_SOLID || this == LAND_CUTOUT || this == LAND_TRANSLUCENT || this == SHADOW_SOLID || this == SHADOW_CUTOUT || this == SHADOW_WATER;
    }
}
