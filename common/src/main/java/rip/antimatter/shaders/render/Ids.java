package rip.antimatter.shaders.render;

import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.pack.IdMap;
import rip.antimatter.shaders.pack.LegacyIds;
import rip.antimatter.shaders.pack.ShaderPack;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * A pack's block, item and entity ids resolved against the game's registries once per pack load: block states as a flat
 * table by state id (what the section builders read per block), items and entity types in identity maps. A name the game
 * does not have is skipped, unless it is an older name of something it has ({@link Kin}); when two entries match the
 * same state or item, the first one in the file wins. A block that came after the pack was made takes the id of the
 * block it is made after (poplar leaves those of birch leaves), as long as the pack does not name it itself.
 */
public final class Ids {
    /** By {@code Block.BLOCK_STATE_REGISTRY} id: the pack's id, or -1. Null when block.properties maps nothing. */
    public final int[] blockStates;
    private final Map<Item, Integer> items = new IdentityHashMap<>();
    private final Map<EntityType<?>, Integer> entities = new IdentityHashMap<>();
    /** Names of item.properties and entity.properties that are no item or entity of the game (entity_shadow, name_tag, trim_gold ...). */
    private final Map<String, Integer> named = new HashMap<>();
    public int blockEntries;
    /** The pack has block.properties entries (not the legacy table); only those ids reach drawn block items. */
    private boolean blockFile;
    /**
     * By state id: the layer the pack draws the state in (block.properties layer.*, codes of ShaderBridge.LAYER_*), 0
     * for its own; null when the pack moves nothing. The game keeps the layer with each face here, so a state that
     * already is where the pack wants it is listed too.
     */
    public byte[] layerMoves;
    public int movedStates;
    public int stateCount;
    /** Blocks newer than the pack that took the id of a relative. */
    public int kin;

    private Ids(int[] blockStates) {
        this.blockStates = blockStates;
    }

    public static Ids load(ShaderPack pack) {
        IdMap blocks = read(pack, "block");
        IdMap itemMap = read(pack, "item");
        IdMap entityMap = read(pack, "entity");
        List<IdMap.Entry> entries = new ArrayList<>(blocks.entries);
        boolean legacy = entries.isEmpty() && !hasFile(pack, "block");
        // no block.properties: the numeric ids from before 1.13 that old packs test against (as Iris gives them)
        if (legacy) LegacyIds.BLOCKS.forEach((name, id) -> entries.add(new IdMap.Entry(id, "minecraft", name, Map.of())));
        int[] table = null;
        int mapped = 0, kin = 0;
        if (!entries.isEmpty()) {
            table = new int[Block.BLOCK_STATE_REGISTRY.size()];
            Arrays.fill(table, -1);
            Set<Block> named = new HashSet<>();
            for (IdMap.Entry e : entries) if (tag(e) == null) mapped += give(table, e, block(e, named));
            // blocks that are named win over tags, wherever they stand in the file
            for (IdMap.Entry e : entries) {
                List<Block> blocksOf = tag(e);
                if (blocksOf == null) continue;
                for (Block b : blocksOf) {
                    mapped += give(table, e, b);
                    named.add(b);
                }
            }
            for (Map.Entry<Block, String> k : Kin.blocks().entrySet()) {
                if (named.contains(k.getKey())) continue;
                int more = 0;
                for (IdMap.Entry e : entries) if (e.namespace().equals("minecraft") && Kin.name(e.path()).equals(k.getValue())) more += give(table, e, k.getKey());
                if (more > 0) kin++;
                mapped += more;
            }
        }
        Ids ids = new Ids(table);
        ids.kin = kin;
        if (!blocks.layers.isEmpty()) {
            byte[] moves = new byte[Block.BLOCK_STATE_REGISTRY.size()];
            for (IdMap.Entry e : blocks.layers) {
                List<Block> of = tag(e);
                Block one = of == null ? block(e, null) : null;
                for (Block block : of != null ? of : one == null ? List.<Block>of() : List.of(one)) {
                    for (BlockState st : block.getStateDefinition().getPossibleStates()) {
                        int sid = Block.BLOCK_STATE_REGISTRY.getId(st);
                        if (sid < 0 || sid >= moves.length || moves[sid] != 0 || !matches(st, e.properties())) continue;
                        moves[sid] = (byte) (e.id() == 2 ? 3 : e.id()); // one cutout layer here
                        ids.movedStates++;
                    }
                }
            }
            if (ids.movedStates > 0) ids.layerMoves = moves;
        }
        ids.blockEntries = blocks.entries.size();
        ids.blockFile = !blocks.entries.isEmpty();
        ids.stateCount = mapped;
        for (IdMap.Entry e : itemMap.entries) {
            Identifier id = Identifier.tryBuild(e.namespace(), e.path());
            if (id == null) continue;
            Optional<Item> i = item(id);
            if (i.isPresent()) ids.items.putIfAbsent(i.get(), e.id());
            else ids.named.putIfAbsent("item " + id, e.id());
        }
        for (IdMap.Entry e : entityMap.entries) {
            Identifier id = Identifier.tryBuild(e.namespace(), e.path());
            if (id == null) continue;
            Optional<EntityType<?>> type = BuiltInRegistries.ENTITY_TYPE.getOptional(id);
            type.ifPresent(t -> ids.entities.putIfAbsent(t, e.id()));
            if (type.isEmpty()) ids.named.putIfAbsent("entity " + id, e.id());
            if (type.isEmpty() && e.namespace().equals("minecraft")) {
                for (EntityType<?> t : Kin.entities(e.path())) ids.entities.putIfAbsent(t, e.id());
            }
        }
        Log.info("Ids: " + blocks.entries.size() + " block entries (" + mapped + " states, " + kin + " newer blocks by their relatives), " + ids.items.size() + " items, "
                + ids.entities.size() + " entity types" + (ids.layerMoves != null ? ", " + ids.movedStates + " states in a layer of the pack's choice" : ""));
        return ids;
    }

    /** The blocks of a tag entry (%minecraft:leaves, %logs), or null for an entry that names a block. */
    private static List<Block> tag(IdMap.Entry e) {
        boolean first = e.namespace().startsWith("%"), second = e.path().startsWith("%");
        if (!first && !second) return null;
        Identifier id = Identifier.tryBuild(first ? e.namespace().substring(1) : e.namespace(), second ? e.path().substring(1) : e.path());
        List<Block> out = new ArrayList<>();
        if (id != null) for (var h : BuiltInRegistries.BLOCK.getTagOrEmpty(TagKey.create(Registries.BLOCK, id))) out.add(h.value());
        return out;
    }

    private static Block block(IdMap.Entry e, Set<Block> named) {
        Identifier id = Identifier.tryBuild(e.namespace(), e.namespace().equals("minecraft") ? Kin.name(e.path()) : e.path());
        Block b = id == null ? null : BuiltInRegistries.BLOCK.getOptional(id).orElse(null);
        if (b != null && named != null) named.add(b);
        return b;
    }

    private static Optional<Item> item(Identifier id) {
        return BuiltInRegistries.ITEM.getOptional(id.getNamespace().equals("minecraft") ? Identifier.withDefaultNamespace(Kin.name(id.getPath())) : id);
    }

    /** The entry's id for every state of the block it matches that has none yet; how many. */
    private static int give(int[] table, IdMap.Entry e, Block block) {
        if (block == null) return 0;
        int n = 0;
        for (BlockState st : block.getStateDefinition().getPossibleStates()) {
            int sid = Block.BLOCK_STATE_REGISTRY.getId(st);
            if (sid >= 0 && sid < table.length && table[sid] < 0 && matches(st, e.properties())) {
                table[sid] = e.id();
                n++;
            }
        }
        return n;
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
        Item it = stack == null || stack.isEmpty() ? Items.AIR : stack.getItem();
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
        return e == null ? -1 : entity(e.getType());
    }

    /** For the game's extracted entity states, which keep the type. */
    public int entity(EntityType<?> type) {
        Integer id = type == null ? null : entities.get(type);
        return id == null ? -1 : id;
    }

    /**
     * The id of something that is drawn like an entity and is none: name_tag, entity_shadow, entity_flame,
     * zombie_villager_converting, current_player, end_crystal_beam. {@code fallback} when the pack does not list it (what
     * the entity itself has, say).
     */
    public int special(String name, int fallback) {
        return named.getOrDefault("entity minecraft:" + name, fallback);
    }

    /** The id of a drawn part of an outfit by its name in item.properties: an item (iron_helmet), trim_MATERIAL, player_cape, elytra_with_cape. 0 when the pack does not list it. */
    public int outfit(Identifier name) {
        Optional<Item> i = item(name);
        Integer id = i.isPresent() ? items.get(i.get()) : named.get("item " + name);
        return id == null ? 0 : id;
    }

    /** The light a held stack gives (its block's emission), 0 for anything else. */
    public static int lightOf(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !(stack.getItem() instanceof BlockItem bi)) {
            return 0;
        }
        return bi.getBlock().defaultBlockState().getLightEmission();
    }

    /** Names packs still use, and what blocks that came after 1.21.1 are made after. */
    static final class Kin {
        private static final Map<String, String> RENAMED = Map.of("chain", "iron_chain", "grass", "short_grass");
        private static final String[] STAGES = {"waxed_", "exposed_", "weathered_", "oxidized_"};
        private static Map<Block, String> blocks;

        /** Today's name of a block or item. */
        static String name(String path) {
            return RENAMED.getOrDefault(path, path);
        }

        /** Entity types that were one type in older versions. */
        static List<EntityType<?>> entities(String old) {
            List<EntityType<?>> out = new ArrayList<>();
            for (EntityType<?> t : BuiltInRegistries.ENTITY_TYPE) {
                String n = BuiltInRegistries.ENTITY_TYPE.getKey(t).getPath();
                if (switch (old) {
                    case "boat" -> (n.endsWith("_boat") || n.endsWith("_raft")) && !n.contains("_chest_");
                    case "chest_boat" -> n.contains("_chest_boat") || n.contains("_chest_raft");
                    case "potion" -> n.equals("splash_potion") || n.equals("lingering_potion");
                    default -> false;
                }) out.add(t);
            }
            return out;
        }

        /** Each newer block with the name of its relative. */
        static synchronized Map<Block, String> blocks() {
            if (blocks == null) {
                Map<Block, String> m = new HashMap<>();
                for (Block b : BuiltInRegistries.BLOCK) {
                    Identifier id = BuiltInRegistries.BLOCK.getKey(b);
                    String like = id.getNamespace().equals("minecraft") ? relative(id.getPath()) : null;
                    if (like != null) m.put(b, like);
                }
                blocks = m;
            }
            return blocks;
        }

        static String relative(String n) {
            String like = one(n);
            return like == null || like.equals(n) ? null : like;
        }

        private static String one(String n) {
            if (n.endsWith("_poplar_leaves")) return "birch_leaves";
            if (n.contains("poplar")) return n.replace("poplar", "birch");
            if (n.contains("pale_oak")) return n.replace("pale_oak", "dark_oak");
            if (n.endsWith("_concrete_slab") || n.endsWith("_concrete_stairs") || n.endsWith("_wool_slab") || n.endsWith("_wool_stairs")) return n.substring(0, n.lastIndexOf('_'));
            if (n.endsWith("_shelf")) return n.replace("_shelf", "_planks");
            String plain = n;
            for (String s : STAGES) plain = plain.startsWith(s) ? plain.substring(s.length()) : plain;
            switch (plain) {
                case "lightning_rod": return "lightning_rod";
                case "copper_bars": return "iron_bars";
                case "copper_chain": return "iron_chain";
                case "copper_lantern": return "lantern";
                case "copper_chest": return "chest";
                case "copper_golem_statue": return "copper_block";
                default:
            }
            if (n.startsWith("calcite_") || n.startsWith("polished_calcite")) return "calcite";
            if (n.startsWith("packed_ice_") || n.equals("chiseled_packed_ice")) return "packed_ice";
            if (n.startsWith("snow_brick")) return "snow_block";
            return switch (n) {
                case "copper_torch" -> "torch";
                case "copper_wall_torch" -> "wall_torch";
                case "brittle_ice" -> "ice";
                case "pale_moss_block" -> "moss_block";
                case "pale_moss_carpet" -> "moss_carpet";
                case "pale_hanging_moss" -> "hanging_roots";
                case "bush", "firefly_bush", "red_shrub", "short_dry_grass" -> "short_grass";
                case "tall_dry_grass" -> "fern";
                case "wildflowers", "leaf_litter" -> "pink_petals";
                case "golden_dandelion" -> "dandelion";
                case "open_eyeblossom", "closed_eyeblossom", "cactus_flower" -> "poppy";
                case "potted_golden_dandelion" -> "potted_dandelion";
                case "potted_open_eyeblossom", "potted_closed_eyeblossom" -> "potted_poppy";
                case "shelf_mushroom" -> "brown_mushroom";
                case "straw_bed" -> "hay_block";
                default -> null;
            };
        }
    }
}
