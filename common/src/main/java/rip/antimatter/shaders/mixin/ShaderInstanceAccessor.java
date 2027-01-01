package rip.antimatter.shaders.mixin;

import net.minecraft.client.renderer.ShaderInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Vanilla's cache of the program in use: our passes use their own programs, so it is told to rebind afterwards. */
@Mixin(ShaderInstance.class)
public interface ShaderInstanceAccessor {
    @Accessor("lastProgramId")
    static void antimatterShaders$setLastProgramId(int id) {
        throw new AssertionError();
    }

    @Accessor("lastAppliedShader")
    static void antimatterShaders$setLastAppliedShader(ShaderInstance s) {
        throw new AssertionError();
    }
}
