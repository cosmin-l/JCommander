package commander.tui;

import commander.Config;
import commander.vfs.ExternalFs;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** The system clipboard where a tool for it exists, plus a file shared by all instances and OSC 52. */
public final class Clipboard {
    private Clipboard() {}
    private static Path file() { return Config.file("clipboard"); }

    /** Command that stores (or prints) the clipboard, or null. The options clipboard_store and clipboard_paste override it. */
    private static List<String> tool(boolean store) {
        String own = Config.str(store ? "clipboard_store" : "clipboard_paste", "");
        if (!own.isBlank()) return List.of(own.trim().split("\\s+"));
        if (Config.MAC) return List.of(store ? "pbcopy" : "pbpaste");
        if (Config.WINDOWS) return null;
        if (System.getenv("WAYLAND_DISPLAY") != null && ExternalFs.which("wl-copy") != null) return store ? List.of("wl-copy") : List.of("wl-paste", "-n");
        if (System.getenv("DISPLAY") == null) return null;
        if (ExternalFs.which("xclip") != null) return store ? List.of("xclip", "-selection", "clipboard", "-i") : List.of("xclip", "-selection", "clipboard", "-o");
        if (ExternalFs.which("xsel") != null) return store ? List.of("xsel", "-b", "-i") : List.of("xsel", "-b", "-o");
        return null;
    }

    private static String system() {
        if (Ui.term == null || !Config.flag("system_clipboard", true)) return null;
        try {
            List<String> t = tool(false);
            if (t == null) return Config.WINDOWS ? WinConsole.clipboard() : null;
            Process p = new ProcessBuilder(t).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            p.getOutputStream().close();
            Thread guard = new Thread(() -> { try { if (!p.waitFor(3, TimeUnit.SECONDS)) p.destroyForcibly(); } catch (InterruptedException ignored) { } });
            guard.setDaemon(true);
            guard.start();
            String s = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            return p.waitFor() == 0 ? s : null;
        } catch (IOException | RuntimeException | LinkageError e) { return null; }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); return null; }
    }

    public static String get() {
        String s = system();
        if (s != null && !s.isEmpty()) return s.replace("\r\n", "\n");
        try { return Files.readString(file()); } catch (IOException e) { return ""; }
    }

    public static void set(String s) {
        try { Files.createDirectories(Config.dir); Files.writeString(file(), s); } catch (IOException ignored) { }
        if (Ui.term == null) return;
        if (Config.flag("system_clipboard", true)) try {
            List<String> t = tool(true);
            if (t == null) { if (Config.WINDOWS && WinConsole.clipboard(s.replace("\r\n", "\n").replace("\n", "\r\n"))) return; }
            else {
                Process p = new ProcessBuilder(t).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
                try (OutputStream o = p.getOutputStream()) { o.write(s.getBytes(StandardCharsets.UTF_8)); }
            }
        } catch (IOException | RuntimeException | LinkageError ignored) { }
        if (s.length() < 70000 && Config.flag("osc52", true))
            Ui.term.write("\033]52;c;" + Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8)) + "\007");
    }
}
