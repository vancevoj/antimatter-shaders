package rip.antimatter.shaders.mixin.vk;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import rip.antimatter.shaders.vk.LandData;
import java.util.Arrays;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Only in a section build. A pack never changes the game's vertex stride or light coordinates. */
@Mixin(BufferBuilder.class)
abstract class LandVerticesMixin {
    @Shadow @Final private boolean blockFormat;
    @Shadow private int vertices;
    @Unique private long[] antimatterShaders$materials;

    @Inject(method = "beginVertex", at = @At("HEAD"))
    private void antimatterShaders$face(CallbackInfoReturnable<Long> ci) {
        if (!blockFormat || (vertices & 3) != 0) return;
        long material = LandData.material();
        if (material == 0) return;
        int index = vertices >> 2;
        long[] data = antimatterShaders$materials;
        if (data == null) data = antimatterShaders$materials = new long[Math.max(128, index + 1)];
        if (index >= data.length) data = antimatterShaders$materials = Arrays.copyOf(data, Math.max(index + 1, data.length * 2));
        data[index] = material;
    }

    @Inject(method = "build", at = @At("RETURN"))
    private void antimatterShaders$built(CallbackInfoReturnable<MeshData> ci) {
        long[] data = antimatterShaders$materials;
        if (data == null) return;
        antimatterShaders$materials = null;
        MeshData mesh = ci.getReturnValue();
        if (mesh != null && mesh.drawState().vertexCount() % 4 == 0) {
            mesh.antimatter$materials = Arrays.copyOf(data, mesh.drawState().vertexCount() >> 2);
        }
    }
}
