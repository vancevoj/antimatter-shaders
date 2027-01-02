package rip.antimatter.shaders.vk;

/** A compiled pipeline of the game knows what it was made from (mixin/vk/PipelineNameMixin). */
public interface PipelineName {
    String antimatterShaders$name();

    void antimatterShaders$name(String name);
}
