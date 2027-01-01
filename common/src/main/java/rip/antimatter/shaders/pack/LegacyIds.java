package rip.antimatter.shaders.pack;

import java.util.HashMap;
import java.util.Map;

/**
 * Block ids for packs without a block.properties: the numeric ids blocks had before the 1.13 flattening (old packs test
 * mc_Entity.x against them, for example 18 for leaves and 31 for tall grass), by the modern block name. Every variant
 * that was one numeric block shares its id (all wool 35, all stained glass 95, both kinds of log 17 and 162).
 */
public final class LegacyIds {
    private LegacyIds() {
    }

    public static final Map<String, Integer> BLOCKS = new HashMap<>();

    private static void put(int id, String... names) {
        for (String n : names) {
            BLOCKS.putIfAbsent(n, id);
        }
    }

    private static final String[] COLORS = {"white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray", "light_gray",
            "cyan", "purple", "blue", "brown", "green", "red", "black"};
    private static final String[] WOODS_1 = {"oak", "spruce", "birch", "jungle"};
    private static final String[] WOODS_2 = {"acacia", "dark_oak"};

    private static void colored(int id, String suffix) {
        for (String c : COLORS) {
            put(id, c + "_" + suffix);
        }
    }

    static {
        put(1, "stone", "granite", "polished_granite", "diorite", "polished_diorite", "andesite", "polished_andesite");
        put(2, "grass_block");
        put(3, "dirt", "coarse_dirt", "podzol");
        put(4, "cobblestone");
        put(5, "oak_planks", "spruce_planks", "birch_planks", "jungle_planks", "acacia_planks", "dark_oak_planks");
        put(6, "oak_sapling", "spruce_sapling", "birch_sapling", "jungle_sapling", "acacia_sapling", "dark_oak_sapling");
        put(7, "bedrock");
        put(8, "flowing_water");
        put(9, "water");
        put(10, "flowing_lava");
        put(11, "lava");
        put(12, "sand", "red_sand");
        put(13, "gravel");
        put(14, "gold_ore");
        put(15, "iron_ore");
        put(16, "coal_ore");
        for (String w : WOODS_1) {
            put(17, w + "_log", w + "_wood");
            put(18, w + "_leaves");
        }
        put(19, "sponge", "wet_sponge");
        put(20, "glass");
        put(21, "lapis_ore");
        put(22, "lapis_block");
        put(23, "dispenser");
        put(24, "sandstone", "chiseled_sandstone", "cut_sandstone");
        put(25, "note_block");
        colored(26, "bed");
        put(27, "powered_rail");
        put(28, "detector_rail");
        put(29, "sticky_piston");
        put(30, "cobweb");
        put(31, "short_grass", "fern", "grass");
        put(32, "dead_bush");
        put(33, "piston");
        put(34, "piston_head");
        colored(35, "wool");
        put(36, "moving_piston");
        put(37, "dandelion");
        put(38, "poppy", "blue_orchid", "allium", "azure_bluet", "red_tulip", "orange_tulip", "white_tulip", "pink_tulip", "oxeye_daisy");
        put(39, "brown_mushroom");
        put(40, "red_mushroom");
        put(41, "gold_block");
        put(42, "iron_block");
        put(43, "smooth_stone", "smooth_sandstone", "smooth_quartz");
        put(44, "stone_slab", "smooth_stone_slab", "sandstone_slab", "cobblestone_slab", "brick_slab", "stone_brick_slab", "nether_brick_slab",
                "quartz_slab", "petrified_oak_slab");
        put(45, "bricks");
        put(46, "tnt");
        put(47, "bookshelf");
        put(48, "mossy_cobblestone");
        put(49, "obsidian");
        put(50, "torch", "wall_torch");
        put(51, "fire");
        put(52, "spawner");
        put(53, "oak_stairs");
        put(54, "chest");
        put(55, "redstone_wire");
        put(56, "diamond_ore");
        put(57, "diamond_block");
        put(58, "crafting_table");
        put(59, "wheat");
        put(60, "farmland");
        put(61, "furnace");
        put(63, "oak_sign");
        put(64, "oak_door");
        put(65, "ladder");
        put(66, "rail");
        put(67, "cobblestone_stairs");
        put(68, "oak_wall_sign");
        put(69, "lever");
        put(70, "stone_pressure_plate");
        put(71, "iron_door");
        put(72, "oak_pressure_plate");
        put(73, "redstone_ore");
        put(75, "redstone_wall_torch");
        put(76, "redstone_torch");
        put(77, "stone_button");
        put(78, "snow");
        put(79, "ice");
        put(80, "snow_block");
        put(81, "cactus");
        put(82, "clay");
        put(83, "sugar_cane");
        put(84, "jukebox");
        put(85, "oak_fence");
        put(86, "carved_pumpkin", "pumpkin");
        put(87, "netherrack");
        put(88, "soul_sand");
        put(89, "glowstone");
        put(90, "nether_portal");
        put(91, "jack_o_lantern");
        put(92, "cake");
        put(93, "repeater");
        colored(95, "stained_glass");
        put(96, "oak_trapdoor");
        put(97, "infested_stone", "infested_cobblestone", "infested_stone_bricks");
        put(98, "stone_bricks", "mossy_stone_bricks", "cracked_stone_bricks", "chiseled_stone_bricks");
        put(99, "brown_mushroom_block");
        put(100, "red_mushroom_block", "mushroom_stem");
        put(101, "iron_bars");
        put(102, "glass_pane");
        put(103, "melon");
        put(104, "pumpkin_stem", "attached_pumpkin_stem");
        put(105, "melon_stem", "attached_melon_stem");
        put(106, "vine");
        put(107, "oak_fence_gate");
        put(108, "brick_stairs");
        put(109, "stone_brick_stairs");
        put(110, "mycelium");
        put(111, "lily_pad");
        put(112, "nether_bricks");
        put(113, "nether_brick_fence");
        put(114, "nether_brick_stairs");
        put(115, "nether_wart");
        put(116, "enchanting_table");
        put(117, "brewing_stand");
        put(118, "cauldron", "water_cauldron", "lava_cauldron", "powder_snow_cauldron");
        put(119, "end_portal");
        put(120, "end_portal_frame");
        put(121, "end_stone");
        put(122, "dragon_egg");
        put(123, "redstone_lamp");
        put(125, "oak_slab");
        put(126, "spruce_slab", "birch_slab", "jungle_slab", "acacia_slab", "dark_oak_slab");
        put(127, "cocoa");
        put(128, "sandstone_stairs");
        put(129, "emerald_ore");
        put(130, "ender_chest");
        put(131, "tripwire_hook");
        put(132, "tripwire");
        put(133, "emerald_block");
        put(134, "spruce_stairs");
        put(135, "birch_stairs");
        put(136, "jungle_stairs");
        put(137, "command_block");
        put(138, "beacon");
        put(139, "cobblestone_wall", "mossy_cobblestone_wall");
        put(140, "flower_pot");
        put(141, "carrots");
        put(142, "potatoes");
        put(143, "oak_button");
        put(144, "skeleton_skull", "wither_skeleton_skull", "zombie_head", "player_head", "creeper_head", "dragon_head");
        put(145, "anvil", "chipped_anvil", "damaged_anvil");
        put(146, "trapped_chest");
        put(147, "light_weighted_pressure_plate");
        put(148, "heavy_weighted_pressure_plate");
        put(149, "comparator");
        put(151, "daylight_detector");
        put(152, "redstone_block");
        put(153, "nether_quartz_ore");
        put(154, "hopper");
        put(155, "quartz_block", "chiseled_quartz_block", "quartz_pillar");
        put(156, "quartz_stairs");
        put(157, "activator_rail");
        put(158, "dropper");
        colored(159, "terracotta");
        colored(160, "stained_glass_pane");
        for (String w : WOODS_2) {
            put(161, w + "_leaves");
            put(162, w + "_log", w + "_wood");
        }
        put(163, "acacia_stairs");
        put(164, "dark_oak_stairs");
        put(165, "slime_block");
        put(166, "barrier");
        put(167, "iron_trapdoor");
        put(168, "prismarine", "prismarine_bricks", "dark_prismarine");
        put(169, "sea_lantern");
        put(170, "hay_block");
        colored(171, "carpet");
        put(172, "terracotta");
        put(173, "coal_block");
        put(174, "packed_ice");
        put(175, "sunflower", "lilac", "tall_grass", "large_fern", "rose_bush", "peony");
        put(176, "white_banner");
        put(177, "white_wall_banner");
        put(178, "daylight_detector");
        put(179, "red_sandstone", "chiseled_red_sandstone", "cut_red_sandstone");
        put(180, "red_sandstone_stairs");
        put(182, "red_sandstone_slab");
        put(183, "spruce_fence_gate");
        put(184, "birch_fence_gate");
        put(185, "jungle_fence_gate");
        put(186, "dark_oak_fence_gate");
        put(187, "acacia_fence_gate");
        put(188, "spruce_fence");
        put(189, "birch_fence");
        put(190, "jungle_fence");
        put(191, "dark_oak_fence");
        put(192, "acacia_fence");
        put(193, "spruce_door");
        put(194, "birch_door");
        put(195, "jungle_door");
        put(196, "acacia_door");
        put(197, "dark_oak_door");
        put(198, "end_rod");
        put(199, "chorus_plant");
        put(200, "chorus_flower");
        put(201, "purpur_block");
        put(202, "purpur_pillar");
        put(203, "purpur_stairs");
        put(205, "purpur_slab");
        put(206, "end_stone_bricks");
        put(207, "beetroots");
        put(208, "dirt_path");
        put(209, "end_gateway");
        put(210, "repeating_command_block");
        put(211, "chain_command_block");
        put(212, "frosted_ice");
        put(213, "magma_block");
        put(214, "nether_wart_block");
        put(215, "red_nether_bricks");
        put(216, "bone_block");
        put(217, "structure_void");
        put(218, "observer");
        for (int c = 0; c < 16; c++) {
            put(219 + c, COLORS[c] + "_shulker_box"); // one id per colour, 219 to 234
            put(235 + c, COLORS[c] + "_glazed_terracotta"); // 235 to 250
        }
        put(229, "shulker_box");
        colored(251, "concrete");
        colored(252, "concrete_powder");
        put(255, "structure_block");
    }
}
