package rip.antimatter.shaders.lamps;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

/** What the versions of the game call by other names. */
final class LightOf {
    private LightOf() {
    }

    /** How much of the light that comes in a block keeps, 0 to 15. */
    static int takes(BlockState s) {
        return s.getLightBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
    }

    /** The lowest section of a chunk. */
    static int lowest(Level l) {
        return l.getMinSection();
    }
}
