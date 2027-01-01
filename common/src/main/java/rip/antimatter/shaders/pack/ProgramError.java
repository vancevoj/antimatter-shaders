package rip.antimatter.shaders.pack;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A program that did not translate, compile or link, for the error screen: the program, the stage, and each driver
 * message mapped back to the pack file and line it points at (through the include expansion: the translator keeps the
 * body's line breaks and restarts numbering at its {@code #line 1}). Driver log formats: Mesa {@code 0:12(5): error: ...},
 * NVIDIA {@code 0(12) : error C1008: ...}, AMD, Intel and Apple {@code ERROR: 0:12: ...}. Pure data, unit tested.
 *
 * @param program the program name (composite2, gbuffers_terrain), or the pack name for a whole-pack failure
 * @param stage   vertex, geometry, fragment, link, or null (translation or loading)
 * @param detail  what the program was for ("solid terrain"), or ""
 */
public record ProgramError(String program, String stage, String detail, List<Message> messages) {
    /**
     * One driver message. {@code file} is the pack file ({@code shaders/lib/x.glsl}) or null when the line is not in
     * the pack's text (generated code, or a log line without a line number); {@code line} is 1-based there, else the
     * driver's line or 0; {@code source} is the pack's line, trimmed, or null.
     */
    public record Message(String file, int line, String source, String text) {
    }

    /** Thrown by the compile helpers: the short message as before, with the whole driver log kept. */
    public static final class CompileException extends IllegalStateException {
        public final String program;
        public final String stage;
        public final String log;

        public CompileException(String program, String stage, String log, String shortMessage) {
            super(shortMessage);
            this.program = program;
            this.stage = stage;
            this.log = log;
        }
    }

    private static final Pattern MESA = Pattern.compile("^\\s*(\\d+):(\\d+)\\((\\d+)\\)\\s*:\\s*(.*)$");
    private static final Pattern NVIDIA = Pattern.compile("^\\s*(\\d+)\\((\\d+)\\)\\s*:\\s*(.*)$");
    private static final Pattern GENERIC = Pattern.compile("^\\s*(ERROR|WARNING)\\s*:\\s*(\\d+):(\\d+)\\s*:\\s*(.*)$");
    private static final Pattern VANILLA = Pattern.compile("Couldn't compile (vertex|fragment) program \\([^)]*\\) : (.*)", Pattern.DOTALL);
    private static final int MAX_MESSAGES = 24;

    /** A driver log line: source string, line (0 when it has none), text. */
    public record LogLine(int source, int line, String text) {
        boolean warning() {
            String l = text.toLowerCase(Locale.ROOT);
            return l.startsWith("warning") || l.contains(" warning");
        }
    }

    /** Splits a driver log into its messages. */
    public static List<LogLine> parseLog(String log) {
        List<LogLine> out = new ArrayList<>();
        if (log == null) {
            return out;
        }
        for (String raw : log.split("\r?\n")) {
            String l = raw.strip();
            if (l.isEmpty()) {
                continue;
            }
            Matcher m = MESA.matcher(l);
            if (m.matches()) {
                out.add(new LogLine(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), m.group(4).strip()));
                continue;
            }
            m = NVIDIA.matcher(l);
            if (m.matches()) {
                out.add(new LogLine(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), m.group(3).strip()));
                continue;
            }
            m = GENERIC.matcher(l);
            if (m.matches()) {
                out.add(new LogLine(Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)),
                        m.group(1).toLowerCase(Locale.ROOT) + ": " + m.group(4).strip()));
                continue;
            }
            out.add(new LogLine(0, 0, l));
        }
        // errors only when there are any; warnings are noise next to them
        boolean anyError = out.stream().anyMatch(x -> !x.warning());
        if (anyError) {
            out.removeIf(LogLine::warning);
        }
        return out;
    }

    /**
     * The error for a program that failed in {@code folder} of {@code pack} ({@code pack} may be null: no line
     * mapping). Understands {@link CompileException}, vanilla's "Couldn't compile ..." (gbuffers programs built as
     * shader instances), and anything else as a one-line message.
     */
    public static ProgramError of(ShaderPack pack, String folder, String program, String detail, Throwable t) {
        String stage = null;
        String log = null;
        for (Throwable c = t; c != null && log == null; c = c.getCause()) {
            if (c instanceof CompileException ce) {
                stage = ce.stage;
                log = ce.log;
            } else if (c.getMessage() != null) {
                Matcher m = VANILLA.matcher(c.getMessage());
                if (m.find()) {
                    stage = m.group(1);
                    log = m.group(2);
                }
            }
        }
        if (log == null) {
            String msg = t.getMessage() == null ? t.toString() : t.getMessage();
            return new ProgramError(program, null, detail == null ? "" : detail, List.of(new Message(null, 0, null, msg.strip())));
        }
        return fromLog(pack, folder, program, stage, detail, log);
    }

    /** The error for a driver log of one stage ({@code vertex}, {@code geometry}, {@code fragment} or {@code link}). */
    public static ProgramError fromLog(ShaderPack pack, String folder, String program, String stage, String detail, String log) {
        String ext = switch (stage == null ? "" : stage) {
            case "vertex" -> ".vsh";
            case "geometry" -> ".gsh";
            case "fragment" -> ".fsh";
            default -> null;
        };
        List<ShaderPack.Origin> origins = null;
        if (pack != null && ext != null && folder != null) {
            try {
                origins = pack.origins(folder + "/" + program + ext);
            } catch (IOException | RuntimeException e) {
                origins = null;
            }
        }
        List<Message> out = new ArrayList<>();
        for (LogLine l : parseLog(log)) {
            if (out.size() >= MAX_MESSAGES) {
                break;
            }
            if (origins != null && l.source() == 0 && l.line() >= 1 && l.line() <= origins.size()) {
                ShaderPack.Origin o = origins.get(l.line() - 1);
                if (o.line() > 0) {
                    out.add(new Message(o.file(), o.line(), sourceLine(pack, o), l.text()));
                    continue;
                }
            }
            out.add(new Message(null, l.line(), null, l.text()));
        }
        if (out.isEmpty()) {
            out.add(new Message(null, 0, null, log == null || log.isBlank() ? "no driver log" : log.strip()));
        }
        return new ProgramError(program, stage, detail == null ? "" : detail, Collections.unmodifiableList(out));
    }

    private static String sourceLine(ShaderPack pack, ShaderPack.Origin o) {
        try {
            String text = pack.src.text(o.file());
            if (text == null) {
                return null;
            }
            String[] lines = text.replace("\r", "").split("\n", -1);
            return o.line() <= lines.length ? lines[o.line() - 1].strip() : null;
        } catch (IOException e) {
            return null;
        }
    }

    /** Driver messages at one place: the pack file and line (or none), that line of the pack, and the messages. */
    public record Group(String file, int line, String source, List<String> texts) {
    }

    /** The messages grouped by place, in order (a driver often says several things about one line). */
    public List<Group> groups() {
        List<Group> out = new ArrayList<>();
        for (Message m : messages) {
            Group last = out.isEmpty() ? null : out.get(out.size() - 1);
            if (last != null && Objects.equals(last.file(), m.file()) && last.line() == m.line() && m.line() > 0) {
                last.texts().add(m.text());
            } else {
                List<String> t = new ArrayList<>();
                t.add(m.text());
                out.add(new Group(m.file(), m.line(), m.source(), t));
            }
        }
        return out;
    }

    /** "shaders/lib/x.glsl:12", "generated line 12", or "". */
    public static String where(Group g) {
        return where(new Message(g.file(), g.line(), null, ""));
    }

    /**
     * Adds an error to a list, folded into an earlier one of the same program with the same messages (one program
     * that renders several terrain layers fails once, not five times).
     */
    public static void add(List<ProgramError> list, ProgramError e) {
        for (int i = 0; i < list.size(); i++) {
            ProgramError p = list.get(i);
            if (p.program.equals(e.program) && Objects.equals(p.stage, e.stage) && p.messages.equals(e.messages)) {
                list.set(i, new ProgramError(p.program, p.stage, joinDetail(p.detail, e.detail), p.messages));
                return;
            }
        }
        list.add(e);
    }

    /** "solid terrain" and "cutout terrain" become "solid, cutout terrain". */
    static String joinDetail(String a, String b) {
        if (a.isEmpty()) {
            return b;
        }
        if (b.isEmpty() || a.equals(b)) {
            return a;
        }
        String t = " terrain";
        if (a.endsWith(t) && b.endsWith(t)) {
            return a.substring(0, a.length() - t.length()) + ", " + b;
        }
        return a + ", " + b;
    }

    /** A whole-pack failure (nothing compiled, a file missing, an exception while loading). */
    public static ProgramError pack(String packName, String message) {
        return new ProgramError(packName, null, "", List.of(new Message(null, 0, null, message == null ? "failed" : message.strip())));
    }

    /** "composite2 (fragment)", "gbuffers_terrain (vertex, solid terrain)". */
    public String title() {
        StringBuilder sb = new StringBuilder(program);
        if (stage != null || !detail.isEmpty()) {
            sb.append(" (");
            if (stage != null) {
                sb.append(stage);
            }
            if (!detail.isEmpty()) {
                sb.append(stage != null ? ", " : "").append(detail);
            }
            sb.append(')');
        }
        return sb.toString();
    }

    /** "shaders/lib/x.glsl:12", "line 12" (generated code), or "". */
    public static String where(Message m) {
        if (m.file() != null) {
            return m.file() + ":" + m.line();
        }
        return m.line() > 0 ? "generated line " + m.line() : "";
    }

    /** Plain text of a list of errors (the clipboard copy and the log). */
    public static String report(String pack, List<ProgramError> errors) {
        StringBuilder sb = new StringBuilder();
        sb.append("Shader pack ").append(pack).append(": ").append(errors.size()).append(errors.size() == 1 ? " problem" : " problems").append('\n');
        for (ProgramError e : errors) {
            sb.append('\n').append(e.title()).append('\n');
            for (Group g : e.groups()) {
                String w = where(g);
                String indent = "  ";
                if (!w.isEmpty()) {
                    sb.append("  ").append(w).append('\n');
                    if (g.source() != null && !g.source().isEmpty()) {
                        sb.append("    | ").append(g.source()).append('\n');
                    }
                    indent = "    ";
                }
                for (String t : g.texts()) {
                    sb.append(indent).append(t).append('\n');
                }
            }
        }
        return sb.toString();
    }
}
