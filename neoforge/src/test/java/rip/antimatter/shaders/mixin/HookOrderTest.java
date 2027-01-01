package rip.antimatter.shaders.mixin;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

class HookOrderTest {
    /** Antimatter gathers name tags between its two hooks in the same method, both at the usual 1000. Who leaves the method out has to come first. */
    @Test
    void nameTagsAreLeftOutBeforeTheyAreGathered() throws IOException {
        ClassNode c = new ClassNode();
        try (var in = EntityRendererShadowMixin.class.getResourceAsStream("EntityRendererShadowMixin.class")) {
            new ClassReader(in).accept(c, ClassReader.SKIP_CODE);
        }
        AnnotationNode mixin = c.invisibleAnnotations.stream().filter(a -> a.desc.endsWith("/Mixin;")).findFirst().orElseThrow();
        int at = mixin.values.indexOf("priority");
        assertTrue(at >= 0 && (int) mixin.values.get(at + 1) < 1000);
    }
}
