package rip.antimatter.shaders.render;

import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.pack.IdMap;
import rip.antimatter.shaders.pack.ShaderPack;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * A pack's block, item and entity ids resolved against the game's registries once per pack load: block states as a flat
 * table by state id (what Antimatter's mesher reads per block), items and entity types in identity maps. A name the game
 * does not have is skipped; when two entries match the same state or item, the first one in the file wins.
 */
public final class Ids {
    /** By {@code Block.BLOCK_STATE_REGISTRY} id: the pack's id, or -1. Null when block.properties maps nothing. */
    public final int[] blockStates;
    private final Map<Item, Integer> items = new IdentityHashMap<>();
    private final Map<EntityType<?>, Integer> entities = new IdentityHashMap<>();
    public int blockEntries;
    /** The pack has block.properties entries (not the legacy table); only those ids reach drawn block items. */
    private boolean blockFile;
    /**
     * By state id: the chunk layer the pack draws the state in (block.properties layer.*, codes of
     * ShaderBridge.LAYER_*), only where it is not the state's own; null when the pack moves nothing.
     */
    public byte[] layerMoves;
    public int movedStates;
    public int stateCount;

    private Ids(int[] blockStates) {
        this.blockStates = blockStates;
    }

    public static Ids load(ShaderPack pack) {
        IdMap blocks = read(pack, "block");
        IdMap itemMap = read(pack, "item");
        IdMap entityMap = read(pack, "entity");
        int[] table = null;
        int mapped = 0;
        if (blocks.entries.isEmpty() && !hasFile(pack, "block")) {
            // no block.properties: the pre-flattening numeric ids old packs test against (as Iris gives them)
            table = new int[Block.BLOCK_STATE_REGISTRY.size()];
            Arrays.fill(table, -1);
            for (var e : rip.antimatter.shaders.pack.LegacyIds.BLOCKS.entrySet()) {
                var block = BuiltInRegistries.BLOCK.getOptional(ResourceLocation.withDefaultNamespace(e.getKey()));
                if (block.isEmpty()) {
                    continue;
                }
                for (BlockState st : block.get().getStateDefinition().getPossibleStates()) {
                    int sid = Block.BLOCK_STATE_REGISTRY.getId(st);
                    if (sid >= 0 && sid < table.length && table[sid] < 0) {
                        table[sid] = e.getValue();
                        mapped++;
                    }
                }
            }
        }
        if (!blocks.entries.isEmpty()) {
            table = new int[Block.BLOCK_STATE_REGISTRY.size()];
            Arrays.fill(table, -1);
            for (IdMap.Entry e : blocks.entries) {
                ResourceLocation rl = ResourceLocation.tryBuild(e.namespace(), e.path());
                if (rl == null) {
                    continue;
                }
                var block = BuiltInRegistries.BLOCK.getOptional(rl);
                if (block.isEmpty()) {
                    continue;
                }
                for (BlockState st : block.get().getStateDefinition().getPossibleStates()) {
                    if (!matches(st, e.properties())) {
                        continue;
                    }
                    int sid = Block.BLOCK_STATE_REGISTRY.getId(st);
                    if (sid >= 0 && sid < table.length && table[sid] < 0) {
                        table[sid] = e.id();
                        mapped++;
                    }
                }
            }
        }
        Ids ids = new Ids(table);
        if (!blocks.layers.isEmpty()) {
            byte[] moves = new byte[Block.BLOCK_STATE_REGISTRY.size()];
            int moved = 0;
            for (IdMap.Entry e : blocks.layers) {
                ResourceLocation rl = ResourceLocation.tryBuild(e.namespace(), e.path());
                var block = rl == null ? java.util.Optional.<Block>empty() : BuiltInRegistries.BLOCK.getOptional(rl);
                if (block.isEmpty()) {
                    continue;
                }
                for (BlockState st : block.get().getStateDefinition().getPossibleStates()) {
                    int sid = Block.BLOCK_STATE_REGISTRY.getId(st);
                    if (sid < 0 || sid >= moves.length || moves[sid] != 0 || !matches(st, e.properties())) {
                        continue;
                    }
                    if (layerCode(net.minecraft.client.renderer.ItemBlockRenderTypes.getChunkRenderType(st)) == e.id()) {
                        continue; // already drawn there
                    }
                    moves[sid] = (byte) e.id();
                    moved++;
                }
            }
            if (moved > 0) {
                ids.layerMoves = moves;
                ids.movedStates = moved;
            }
        }
        ids.blockEntries = blocks.entries.size();
        ids.blockFile = !blocks.entries.isEmpty();
        ids.stateCount = mapped;
        for (IdMap.Entry e : itemMap.entries) {
            ResourceLocation rl = ResourceLocation.tryBuild(e.namespace(), e.path());
            if (rl != null) {
                BuiltInRegistries.ITEM.getOptional(rl).ifPresent(i -> ids.items.putIfAbsent(i, e.id()));
            }
        }
        for (IdMap.Entry e : entityMap.entries) {
            ResourceLocation rl = ResourceLocation.tryBuild(e.namespace(), e.path());
            if (rl != null) {
                BuiltInRegistries.ENTITY_TYPE.getOptional(rl).ifPresent(t -> ids.entities.putIfAbsent(t, e.id()));
            }
        }
        Log.info("Ids: " + blocks.entries.size() + " block entries (" + mapped + " states), " + ids.items.size() + " items, "
                + ids.entities.size() + " entity types" + (ids.layerMoves != null ? ", " + ids.movedStates + " states in another layer" : ""));
        return ids;
    }

    /** The layer code of a chunk render type (ShaderBridge.LAYER_*), 0 for any other. */
    static int layerCode(net.minecraft.client.renderer.RenderType rt) {
        if (rt == net.minecraft.client.renderer.RenderType.solid()) {
            return 1;
        }
        if (rt == net.minecraft.client.renderer.RenderType.cutoutMipped()) {
            return 2;
        }
        if (rt == net.minecraft.client.renderer.RenderType.cutout()) {
            return 3;
        }
        return rt == net.minecraft.client.renderer.RenderType.translucent() ? 4 : 0;
    }

    private static boolean hasFile(ShaderPack pack, String kind) {
        try {
            return pack.src.text("shaders/" + kind + ".properties") != null;
        } catch (Exception e) {
            return false;
        }
    }

    private static IdMap read(ShaderPack pack, String kind) {
        try {
            return IdMap.load(pack, kind);
        } catch (Exception e) {
            Log.warn(kind + ".properties not read: " + e);
            return IdMap.parse(Map.of(), kind);
        }
    }

    /** Every listed property has one of its listed values in this state (an unknown property never matches). */
    private static boolean matches(BlockState st, Map<String, List<String>> props) {
        if (props.isEmpty()) {
            return true;
        }
        var def = st.getBlock().getStateDefinition();
        for (Map.Entry<String, List<String>> p : props.entrySet()) {
            Property<?> prop = def.getProperty(p.getKey());
            if (prop == null || !p.getValue().contains(valueName(st, prop))) {
                return false;
            }
        }
        return true;
    }

    private static <T extends Comparable<T>> String valueName(BlockState st, Property<T> prop) {
        return prop.getName(st.getValue(prop));
    }

    /** The pack's id of a block state, or -1. */
    public int block(BlockState state) {
        int[] t = blockStates;
        if (t == null) {
            return -1;
        }
        int sid = Block.BLOCK_STATE_REGISTRY.getId(state);
        return sid >= 0 && sid < t.length ? t[sid] : -1;
    }

    /** The pack's id of an item stack's item (an empty stack is air), 0 when item.properties does not list it. */
    public int item(ItemStack stack) {
        // an empty hand holds air (Complementary maps it: item.40008=air); unlisted items read 0 as on Iris
        Item it = stack == null || stack.isEmpty() ? net.minecraft.world.item.Items.AIR : stack.getItem();
        Integer id = items.get(it);
        return id == null ? 0 : id;
    }

    /**
     * The id of an item being drawn (currentRenderedItemId), as Iris gives it: a block item draws under its block's
     * block.properties id, any other item under its item.properties id, 0 when the pack lists neither. A block item never
     * takes its item.properties id (probe on Iris: a held torch reads 0 in a pack with item.properties but no
     * block.properties; in Complementary it reads the torch block's 10496, which is what makes it glow in hand).
     */
    public int renderedItem(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return 0;
        }
        if (stack.getItem() instanceof BlockItem bi) {
            return blockFile ? Math.max(0, block(bi.getBlock().defaultBlockState())) : 0;
        }
        Integer id = items.get(stack.getItem());
        return id == null ? 0 : id;
    }

    /** The pack's id of an entity's type, or -1. */
    public int entity(Entity e) {
        if (e == null) {
            return -1;
        }
        Integer id = entities.get(e.getType());
        return id == null ? -1 : id;
    }

    /** The light a held stack gives (its block's emission), 0 for anything else. */
    public static int lightOf(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !(stack.getItem() instanceof BlockItem bi)) {
            return 0;
        }
        return bi.getBlock().defaultBlockState().getLightEmission();
    }
}
