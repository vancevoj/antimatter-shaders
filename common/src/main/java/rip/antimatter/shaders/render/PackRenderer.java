package rip.antimatter.shaders.render;

import rip.antimatter.shaders.pack.ProgramError;
import rip.antimatter.shaders.pack.ShaderPack;
import rip.antimatter.shaders.uniform.FrameState;

import java.util.List;

/** What draws the world with a pack: one per loaded pack and dimension. {@code Shaders} makes, keeps and closes it. */
public interface PackRenderer extends AutoCloseable {
    /** Makes the renderer of a pack for a dimension, on a thread of its own while the game goes on; a program that fails goes into {@code problems}, and only a pack that cannot draw at all throws. */
    interface Factory {
        PackRenderer create(ShaderPack pack, String dimension, List<ProgramError> problems) throws Exception;

        /** Everything {@link #create} makes and what it leaves for later, onto the disk only, with few threads. Returns when it is done or was stopped. */
        default void ahead(ShaderPack pack, String dimension, Ahead a) throws Exception {
        }

        /** Render thread, before {@link #create}: what has to be asked there. */
        default void before() {
        }

        /** Render thread, after {@link #create}: whether the world is prepared for the pack too, so that it can take over without gaps. */
        default boolean worldReady() {
            return true;
        }

        /** The standard macros of the graphics device (versions, extensions the translated programs may use). */
        default java.util.Map<String, String> macros() {
            return rip.antimatter.shaders.Shaders.deviceMacros();
        }
    }

    /** Once, on the render thread, right before the first frame: what only that thread can do. */
    default void ready() {
    }

    ShaderPack pack();

    String dimension();

    /** The values of this frame; {@code Shaders} updates them before {@link #beginLevel}. */
    FrameState state();

    /** The world is about to be drawn; the frame's values are up to date. */
    void beginLevel();

    /** The world, the hand and the screen effects are drawn: the pack's last passes, into the main target. */
    void endLevel();

    /** Shaders went off and the pack stays: screen sized buffers may go, compiled programs stay. */
    void release();

    @Override
    void close();
}
