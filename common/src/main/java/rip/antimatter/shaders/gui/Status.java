package rip.antimatter.shaders.gui;

import rip.antimatter.early.Say;
import rip.antimatter.shaders.Progress;
import rip.antimatter.shaders.Shaders;
import net.minecraft.network.chat.Component;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** What the panel of the chosen pack says about it. */
final class Status {
    private static final Pattern LOADED = Pattern.compile("Loaded (.*) in (\\d+) ms");

    private Status() {
    }

    static Component of(String pack, boolean none, boolean on, boolean world) {
        if (pack == null) return Component.translatable(none ? "antimatter_shaders.state.empty" : "antimatter_shaders.state.none");
        if (!on) return Component.translatable("antimatter_shaders.state.off");
        Progress p = Shaders.progress();
        if (p != null) return of(p);
        if (!world) return Component.translatable("antimatter_shaders.state.later");
        Matcher m = LOADED.matcher(Shaders.lastMessage());
        if (m.matches() && m.group(1).equals(pack)) return Component.translatable("antimatter_shaders.state.on_in", m.group(2));
        return Shaders.active() || Shaders.lastMessage().isEmpty() ? Component.translatable("antimatter_shaders.state.on") : Component.literal(Say.t(Shaders.lastMessage()));
    }

    static Component of(Progress p) {
        return switch (p.step()) {
            case READING -> Component.translatable("antimatter_shaders.state.reading");
            case TRANSLATING -> Component.translatable("antimatter_shaders.state.translating", p.done(), p.all());
            case COMPILING -> p.all() == 0 ? Component.translatable("antimatter_shaders.state.reading") : Component.translatable("antimatter_shaders.state.compiling", p.done(), p.all());
            case WORLD -> Component.translatable("antimatter_shaders.state.world");
        };
    }
}
