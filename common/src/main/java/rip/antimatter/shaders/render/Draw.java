package rip.antimatter.shaders.render;

import net.minecraft.client.renderer.RenderType;

/**
 * What the next draws belong to, for the gbuffers program choice and the per-draw uniforms. Render thread only, plain
 * fields: every hook that sets one restores it.
 *
 * <p>Vertices are written long before they are drawn (vanilla's buffer source collects them per render type and draws
 * a batch when another type is asked for, or at the end of the entity and block entity loops). So the scope an entity
 * or block entity renders in is a {@link #tag}, stamped on each buffer builder when it starts; a batch whose type is
 * asked for again under another tag is drawn first ({@code BufferSourceShadersMixin}), and while a batch is drawn its
 * builder's tag is {@link #drawTag}. Most entities of one type share a render type anyway (their texture), so the
 * split costs few extra draws.
 */
public final class Draw {
    // tag kinds (low 3 bits); the id (entity.properties or block.properties, -1 none) is the rest
    public static final int NONE = 0;
    public static final int ENTITY = 1;
    public static final int GLOWING = 2;
    public static final int BLOCK_ENTITY = 3;
    public static final int HAND = 4;
    public static final int HAND_TRANSLUCENT = 5;
    public static final int NO_TAG = -8; // NONE, id -1
    /** No batch is being drawn: the draw takes the scope's tag. */
    public static final int UNSET = Integer.MIN_VALUE;

    // phases: which vanilla pass is running (decides the shared shaders' program)
    public static final int WORLD = 0;
    public static final int SKY = 1;
    public static final int HAND_PHASE = 2;
    public static final int PARTICLES = 3;
    public static final int WEATHER = 4;
    /** Reserved for the shadow pass (entities drawn from the light): the shadow side maps families to shadow programs. */
    public static final int SHADOW = 5;

    /** A pack frame is running (tags are stamped and batches split only then). */
    public static boolean on;
    public static int phase = WORLD;
    /** Tag of the scope vertices are written in now. */
    public static int tag = NO_TAG;
    /** Nesting of entity and block entity scopes (batches are split only at the top level, see the mixin). */
    public static int depth;
    /** Tag and render type of the batch being drawn, or {@link #UNSET} and null. */
    public static int drawTag = UNSET;
    public static RenderType drawType;
    /** The particle render type being drawn is translucent. */
    public static boolean particleTranslucent;
    /** MC_RENDER_STAGE_* of the sky draw being made, or -1. */
    public static int skyStage = -1;
    /** Batches drawn early because their render type was asked for under another tag (per frame, logged). */
    public static int splits;
    /** Id of the item being rendered (currentRenderedItemId: item.properties, else its block's id), 0 none; and of the batch being drawn. */
    public static int item = 0;
    public static int drawItem = Integer.MIN_VALUE;
    private static final int[] ITEM_STACK = new int[16];
    private static final int[] DRAW_ITEM_STACK = new int[16];
    private static int itemDepth;

    /** An item renders (paired with {@link #exitItem}). */
    public static void enterItem(int id) {
        if (itemDepth < ITEM_STACK.length) {
            ITEM_STACK[itemDepth] = item;
        }
        itemDepth++;
        item = id;
    }

    public static void exitItem() {
        if (itemDepth > 0) {
            itemDepth--;
            if (itemDepth < ITEM_STACK.length) {
                item = ITEM_STACK[itemDepth];
            }
        }
    }

    /** The item id of the draw being made: its batch's, else the scope's. */
    public static int currentItem() {
        return drawItem != Integer.MIN_VALUE ? drawItem : item;
    }
    private static final int[] STACK = new int[64];
    private static final int[] DRAW_STACK = new int[16];
    private static final RenderType[] TYPE_STACK = new RenderType[16];
    private static int drawDepth;

    /** Enters an entity or block entity scope (paired with {@link #exit}; a scope a cancel skipped is undone per frame). */
    public static void enter(int scopeTag) {
        if (depth < STACK.length) {
            STACK[depth] = tag;
        }
        depth++;
        tag = scopeTag;
    }

    public static void exit() {
        if (depth > 0) {
            depth--;
            if (depth < STACK.length) {
                tag = STACK[depth];
            }
        }
    }

    /** A batch starts drawing (paired with {@link #endDraw}). */
    public static void beginDraw(int batchTag, int batchItem, RenderType type) {
        if (drawDepth < DRAW_STACK.length) {
            DRAW_STACK[drawDepth] = drawTag;
            DRAW_ITEM_STACK[drawDepth] = drawItem;
            TYPE_STACK[drawDepth] = drawType;
        }
        drawDepth++;
        drawTag = batchTag;
        drawItem = batchItem;
        drawType = type;
    }

    /** Between {@link #beginDraw} and {@link #endDraw}. */
    public static boolean drawing() {
        return drawDepth > 0;
    }

    public static void endDraw() {
        if (drawDepth > 0) {
            drawDepth--;
            if (drawDepth < DRAW_STACK.length) {
                drawTag = DRAW_STACK[drawDepth];
                drawItem = DRAW_ITEM_STACK[drawDepth];
                drawType = TYPE_STACK[drawDepth];
                TYPE_STACK[drawDepth] = null;
            }
        } else {
            drawTag = UNSET;
            drawItem = Integer.MIN_VALUE;
            drawType = null;
        }
    }

    /** Before each top-level entity or block entity of the level's loops: no scope is open (heals a skipped exit). */
    public static void topLevel() {
        depth = 0;
        tag = NO_TAG;
        drawDepth = 0;
        drawTag = UNSET;
        drawItem = Integer.MIN_VALUE;
        drawType = null;
        itemDepth = 0;
        item = 0;
    }

    private Draw() {
    }

    public static int tag(int kind, int id) {
        return id << 3 | kind;
    }

    public static int kind(int tag) {
        return tag & 7;
    }

    public static int id(int tag) {
        return tag >> 3;
    }

    /** The tag of the draw being made: its batch's, else the scope's. */
    public static int current() {
        return drawTag != UNSET ? drawTag : tag;
    }

    /** Back to the frame start state (also when a pack frame ends or fails). */
    public static void reset() {
        phase = WORLD;
        tag = NO_TAG;
        depth = 0;
        drawDepth = 0;
        drawTag = UNSET;
        drawItem = Integer.MIN_VALUE;
        drawType = null;
        itemDepth = 0;
        item = 0;
        particleTranslucent = false;
        skyStage = -1;
    }
}
