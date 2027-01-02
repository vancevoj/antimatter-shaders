package rip.antimatter.shaders.vk;

/** The number of an entity, one up; 0: nobody's (mixin/vk/EntityWhoMixin). */
public interface MoverAccess {
    int antimatterShaders$who();

    void antimatterShaders$who(int id);
}
