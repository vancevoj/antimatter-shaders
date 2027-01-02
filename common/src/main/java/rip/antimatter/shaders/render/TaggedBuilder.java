package rip.antimatter.shaders.render;

/** Duck interface on vanilla's BufferBuilder: the {@link Draw} tag of the scope its batch was started in. */
public interface TaggedBuilder {
    int antimatterShaders$tag();

    void antimatterShaders$setTag(int tag);

    /** The id of the item its batch started in (currentRenderedItemId, 0 none). */
    int antimatterShaders$item();

    void antimatterShaders$setItem(int item);
}
