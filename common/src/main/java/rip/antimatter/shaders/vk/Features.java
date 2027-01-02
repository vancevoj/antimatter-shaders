package rip.antimatter.shaders.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanFeatureSets;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import com.mojang.renderpearl.backend.vulkan.init.VulkanFeature;

import java.util.Set;

/**
 * What packs need of the graphics card beyond what the game asks for. Added to the game's optional features while the
 * device is made; each on its own, so a card without one of them only loses that. Asking costs nothing in the game.
 */
public final class Features {
    /** The device was made with them. */
    public static boolean asked;
    private static final String[] NAMES = {"geometryShader", "tessellationShader", "fragmentStoresAndAtomics", "vertexPipelineStoresAndAtomics", "independentBlend", "dualSrcBlend",
            "depthClamp", "depthBounds", "shaderImageGatherExtended", "shaderStorageImageExtendedFormats", "shaderStorageImageReadWithoutFormat", "shaderStorageImageWriteWithoutFormat",
            "shaderClipDistance", "shaderCullDistance", "shaderInt16", "shaderFloat64", "shaderInt64", "sampleRateShading",
            "shaderSampledImageArrayDynamicIndexing", "shaderStorageImageArrayDynamicIndexing", "shaderStorageBufferArrayDynamicIndexing", "shaderUniformBufferArrayDynamicIndexing"};

    private Features() {
    }

    /** Called for the game's set of optional features (mixin/vk/FeaturesMixin). */
    public static void add(Set<FeatureSet> sets) {
        for (String n : NAMES) {
            try {
                sets.add(new FeatureSet("Shader packs: " + n, Set.of(), Set.of(new VulkanFeature(VulkanFeatureSets.VK10_FEATURES_STRUCT, n))));
            } catch (RuntimeException e) {
                rip.antimatter.shaders.Log.warn("Vulkan feature " + n + ": " + e);
            }
        }
        asked = true;
    }
}
