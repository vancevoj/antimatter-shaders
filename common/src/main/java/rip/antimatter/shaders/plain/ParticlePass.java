package rip.antimatter.shaders.plain;

import net.minecraft.client.particle.ParticleRenderType;

/** Which particles the running {@code ParticleEngine.render} draws. Plain Minecraft always draws all of them at once. */
public final class ParticlePass {
    public static final int ALL = 0, SOLID = 1, BLENDED = 2;
    public static int now = ALL;

    private ParticlePass() {
    }

    public static boolean blended(ParticleRenderType t) {
        return t != ParticleRenderType.PARTICLE_SHEET_OPAQUE && t != ParticleRenderType.PARTICLE_SHEET_LIT;
    }

    public static boolean skips(Object type) {
        return now != ALL && type instanceof ParticleRenderType t && blended(t) != (now == BLENDED);
    }
}
