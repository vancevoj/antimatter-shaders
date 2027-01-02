package rip.antimatter.shaders.gui;

import rip.antimatter.shading.Shaders;
import java.util.ArrayList;
import java.util.List;

final class ErrorScreen extends Widgets {
    private int offset, limit;
    private boolean copied;
    private final String message = String.valueOf(Shaders.error());
    ErrorScreen(Object parent) { super(parent); }
    @Override protected void scroll(int steps) { offset = Math.max(0, Math.min(limit, offset - steps * 3)); }
    @Override protected void paint() {
        title("Shader Errors");
        List<String> lines = new ArrayList<>();
        int width = panelWidth() - 24;
        for (String line : message.split("\\n")) {
            int start = 0, w = 0;
            for (int i = 0; i < line.length(); i++) {
                int letter = pen.width(line.substring(i, i + 1));
                if (w + letter > width) {
                    lines.add(line.substring(start, i));
                    w = 0;
                    start = i;
                }
                w += letter;
            }
            lines.add(line.substring(start));
        }
        int count = Math.max(1, (panelHeight() - 75) / 11);
        limit = Math.max(0, lines.size() - count);
        scroll(0);
        for (int i = 0; i < count && offset + i < lines.size(); i++)
            pen.text(lines.get(offset + i), 12, 28 + i * 11, 1, 0xfff7f9ff);
        if (copied) center("Report copied to the clipboard", panelWidth() / 2, panelHeight() - 42, 0xfff7f9ff);
        button("copy", start(), panelHeight() - 26, half(), "Copy Report", () -> { copyText(message); copied = true; });
        button("done", panelWidth() / 2 + 5, panelHeight() - 26, half(), "Done", this::dismiss);
    }
}
