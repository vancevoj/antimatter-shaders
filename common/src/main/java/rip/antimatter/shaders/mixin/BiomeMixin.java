package rip.antimatter.shaders.mixin;

import rip.antimatter.shaders.uniform.Downfall;
import net.minecraft.world.level.biome.Biome;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/** The uniform rainfall. The field stays private: NeoForge insists on it (it puts a getter for mods' changes in its place). */
@Mixin(Biome.class)
abstract class BiomeMixin implements Downfall {
    @Shadow
    @Final
    private Biome.ClimateSettings climateSettings;

    @Override
    public float antimatterShaders$downfall() {
        return climateSettings.downfall();
    }
}
