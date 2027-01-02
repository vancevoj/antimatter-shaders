package rip.antimatter.shaders.gui;

final class Status {
    private Status() {}
    static String of(boolean chosen, boolean on, boolean world) {
        if (!chosen) return "Choose a shader pack from the list.";
        if (!on) return "Off";
        if (!world) return "On. The programs are compiled when you open a world.";
        return "On";
    }
}
