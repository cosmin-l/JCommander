package commander.app;

import com.pty4j.*;
import commander.Config;
import commander.tui.*;
import commander.tui.LineEdit;
import commander.vfs.VPath;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Runs commands on the normal terminal screen. A persistent subshell lives in a pseudo terminal, so
 * variables, aliases and jobs survive between commands. If that is impossible every command gets its own shell.
 */
public final class Shell {
    private Shell() {}
    public static boolean usePty = true;
    private static Pty pty;

    public static String program() {
        String s = Config.str("shell", "");
        if (!s.isBlank()) return s;
        String e = System.getenv(Config.WINDOWS ? "COMSPEC" : "SHELL");
        return e != null && !e.isBlank() ? e : Config.WINDOWS ? "cmd.exe" : "/bin/sh";
    }

    private static String base() { return Path.of(program()).getFileName().toString().toLowerCase().replaceFirst("\\.exe$", ""); }

    private static boolean power() { return Config.WINDOWS && (base().equals("powershell") || base().equals("pwsh")); }

    /** Command line that starts a program given by its path. */
    public static String invoke(String path) { String q = quote(path); return power() && q.startsWith("'") ? "& " + q : q; }

    /** Quotes a file name for the active shell. */
    public static String quote(String s) {
        if (Config.WINDOWS) {
            if (s.matches("[\\w.:\\\\/+@~-]+")) return s;
            return power() ? "'" + s.replace("'", "''") + "'" : "\"" + s + "\"";
        }
        return s.matches("[\\w./+:@%,=-]+") ? s : "'" + s.replace("'", "'\\''") + "'";
    }

    private static List<String> argv(String cmd) {
        if (Config.WINDOWS) {
            String b = base();
            if (b.equals("cmd")) return List.of(program(), "/d", "/s", "/c", "\"" + cmd + "\"");
            if (b.equals("powershell") || b.equals("pwsh")) return List.of(program(), "-NoLogo", "-Command", cmd);
        }
        return List.of(program(), "-c", cmd);
    }

    /** Process for capturing output without touching the terminal. */
    public static ProcessBuilder capture(String cmd, File dir) {
        ProcessBuilder pb = new ProcessBuilder(argv(cmd));
        if (dir != null) pb.directory(dir);
        return pb;
    }

    /** Runs a command in the foreground. Returns the directory the subshell ended up in, or null. */
    public static String run(String cmd, File dir) {
        Pty p = pty();
        if (p != null) {
            if (p.busy) { Msg.error("The shell is already running a command. Press Ctrl-O to see it."); return null; }
            return p.exec(cmd, dir);
        }
        Ui.suspended(() -> {
            System.out.println(prompt(dir) + cmd);
            System.out.flush();
            direct(cmd, dir);
            if (Config.str("pause_after_run", "never").equals("always")) {
                Ui.term.write("\r\nPress any key to continue...");
                Ui.term.uncook();
                try { while (Ui.term.read(200) == -2) { } } catch (IOException ignored) { }
                Ui.term.write("\r\n");
                Ui.term.cook();
            }
        });
        return null;
    }

    private static String prompt(File dir) { return dir + (Config.WINDOWS ? ">" : "$ "); }

    private static void direct(String cmd, File dir) {
        try {
            ProcessBuilder pb = capture(cmd, dir).inheritIO();
            Process p = pb.start();
            while (true) try { p.waitFor(); break; } catch (InterruptedException ignored) { }
        } catch (IOException e) { System.out.println(e.getMessage()); }
    }

    /** Shows the terminal output behind the panels. Commands can be typed there. Returns the new directory or null. */
    public static String toggle(File dir) {
        Pty p = pty();
        if (p != null) return p.toggle(dir);
        String[] cwd = {dir.getPath()};
        Term t = Ui.term;
        t.leave(false);
        try {
            LineEdit ed = new LineEdit();
            KeyDecoder kd = new KeyDecoder(t::read);
            kd.escTimeout = 300;
            List<String> hist = Config.history("cmdline");
            int hp = hist.size();
            while (true) {
                String pr = prompt(new File(cwd[0]));
                int room = Math.max(10, t.width() - Screen.width(pr) % t.width() - 1);
                int off = Math.max(0, ed.pos - room + 1);
                String vis = Screen.cut(ed.get().substring(off), room);
                t.write("\r\033[K" + pr + vis + "\r\033[" + (Screen.width(pr) + ed.pos - off) + "C");
                Key k = null;
                while (k == null) k = kd.read(200);
                if (k.is("ctrl-o") || k.is("f10") || k.is("eof") || k.isMouse()) { if (k.isMouse()) continue; t.write("\r\033[K"); break; }
                if (k.is("up") || k.is("down")) { hp = Math.max(0, Math.min(hist.size(), hp + (k.is("up") ? -1 : 1))); ed.set(hp < hist.size() ? hist.get(hp) : ""); continue; }
                if (!k.is("enter")) { ed.key(k); continue; }
                String c = ed.get().strip();
                t.write("\r\033[K" + pr + c + "\r\n");
                ed.set("");
                if (c.isEmpty()) continue;
                Config.addHistory("cmdline", c); hist = Config.history("cmdline"); hp = hist.size();
                if (c.equals("exit")) break;
                String cd = cdTarget(c);
                if (cd != null) {
                    try {
                        VPath v = commander.vfs.VfsManager.resolve(VPath.local(cwd[0]), cd.isEmpty() ? "~" : cd);
                        if (v.isLocal() && v.isDir()) cwd[0] = v.nio().toString(); else t.write("No such directory: " + cd + "\r\n");
                    } catch (IOException | RuntimeException e) { t.write(e.getMessage() + "\r\n"); }
                    continue;
                }
                t.cook();
                direct(c, new File(cwd[0]));
                t.uncook();
            }
        } catch (IOException e) { throw new UncheckedIOException(e); }
        finally { t.enter(); Ui.repaint(); }
        return cwd[0];
    }

    /** Argument of a cd command, or null for any other command. */
    public static String cdTarget(String c) {
        c = c.strip();
        if (c.equals("cd") || c.equals("chdir")) return "";
        if (Config.WINDOWS && c.matches("[A-Za-z]:")) return c + "\\";
        if (Config.WINDOWS && c.matches("(?i)cd(\\.\\.|\\\\|/).*") && !c.startsWith("cd /d")) return c.substring(2);
        if (!c.startsWith("cd ") || c.matches(".*(&&|\\|\\||;|\\|).*")) return null;
        c = c.substring(3).strip();
        if (Config.WINDOWS && c.toLowerCase().startsWith("/d ")) c = c.substring(3).strip();
        if (c.length() > 1 && (c.startsWith("'") && c.endsWith("'") || c.startsWith("\"") && c.endsWith("\""))) return c.substring(1, c.length() - 1);
        return Config.WINDOWS ? c : c.replaceAll("\\\\(.)", "$1");
    }

    public static boolean busy() { return pty != null && pty.busy; }
    public static void close() { if (pty != null) pty.p.destroy(); }

    private static Pty pty() {
        if (!usePty || !Ui.term.canForward()) return null;
        if (pty != null && pty.p.isAlive() && pty.program.equals(program())) return pty;
        if (pty != null) { pty.p.destroy(); pty = null; }
        String b = base();
        if (!(Config.WINDOWS ? Set.of("cmd", "powershell", "pwsh") : Set.of("bash", "zsh", "fish", "sh", "dash", "ash", "ksh", "mksh", "ksh93")).contains(b)) return null;
        try { return pty = new Pty(b); }
        catch (IOException | RuntimeException | LinkageError e) { usePty = false; pty = null; return null; }
    }

    /** The subshell. Its prompt reports the current directory with a private escape sequence. */
    private static final class Pty {
        private static final byte[] TAG = "\033]7773;".getBytes(StandardCharsets.US_ASCII);
        final PtyProcess p;
        private final OutputStream in;
        private final ByteArrayOutputStream back = new ByteArrayOutputStream();
        private boolean fg, swallow = !Config.WINDOWS, first = true, typed;
        private int prompts;
        volatile boolean busy;
        private String cwd = "";
        private final String shell;
        final String program = program();

        /** Windows shells report the prompt through their own prompt settings. */
        private static List<String> windowsCommand(String shell, Map<String, String> env) {
            if (shell.equals("cmd")) {
                env.put("PROMPT", "$E]7773;$P$E\\" + env.getOrDefault("PROMPT", "$P$G"));
                return List.of(program());
            }
            String ps = "$global:__cmdr = $function:prompt; function global:prompt { \"$([char]27)]7773;$($ExecutionContext.SessionState.Path.CurrentFileSystemLocation.ProviderPath)$([char]7)\" + (& $global:__cmdr) }";
            return List.of(program(), "-NoLogo", "-NoExit", "-EncodedCommand", Base64.getEncoder().encodeToString(ps.getBytes(StandardCharsets.UTF_16LE)));
        }

        Pty(String shell) throws IOException {
            this.shell = shell;
            Map<String, String> env = new HashMap<>(System.getenv());
            env.put("COMMANDER_PID", String.valueOf(ProcessHandle.current().pid()));
            env.putIfAbsent("TERM", "xterm-256color");
            List<String> argv = Config.WINDOWS ? windowsCommand(shell, env) : List.of(program());
            p = new PtyProcessBuilder(argv.toArray(new String[0])).setEnvironment(env).setDirectory(System.getProperty("user.dir"))
                .setInitialColumns(Ui.scr.w).setInitialRows(Ui.scr.h).setUseWinConPty(true).start();
            in = p.getOutputStream();
            Thread t = new Thread(this::pump, "subshell");
            t.setDaemon(true);
            t.start();
            if (!Config.WINDOWS) send(switch (shell) {
                case "bash" -> " PROMPT_COMMAND=\"${PROMPT_COMMAND:+${PROMPT_COMMAND%;};}printf '\\033]7773;%s\\007' \\\"\\$PWD\\\"\"; HISTCONTROL=ignorespace:$HISTCONTROL\n";
                case "zsh" -> " setopt hist_ignore_space; _cmdr_prompt() { printf '\\033]7773;%s\\007' \"$PWD\" }; precmd_functions+=(_cmdr_prompt)\n";
                case "fish" -> " function _cmdr_prompt --on-event fish_prompt; printf '\\033]7773;%s\\007' \"$PWD\"; end\n";
                default -> " PS1='$(printf \"\\033]7773;%s\\007\" \"$PWD\")'\"${PS1:-$ }\"\n";
            });
            if (!await(0, Config.WINDOWS ? 15000 : 5000)) { p.destroy(); throw new IOException("subshell does not answer"); }
        }

        private void send(String s) throws IOException { in.write(s.getBytes(StandardCharsets.UTF_8)); in.flush(); }

        private void pump() {
            byte[] b = new byte[8192];
            ByteArrayOutputStream out = new ByteArrayOutputStream(), tag = new ByteArrayOutputStream();
            int match = 0;
            try (InputStream is = p.getInputStream()) {
                for (int n; (n = is.read(b)) >= 0; ) {
                    synchronized (this) {
                        for (int i = 0; i < n; i++) {
                            byte c = b[i];
                            if (match == TAG.length) {                       // inside the marker payload
                                boolean st = c == '\\' && tag.size() > 0 && tag.toByteArray()[tag.size() - 1] == 27;   // ends with BEL or ESC \
                                if (c != 7 && !st) { tag.write(c); continue; }
                                emit(out);
                                cwd = tag.toString(StandardCharsets.UTF_8);
                                if (st) cwd = cwd.substring(0, cwd.length() - 1);
                                tag.reset(); match = 0; prompts++; swallow = false; busy = false;
                                notifyAll();
                            } else if (c == TAG[match]) match++;
                            else {
                                if (match > 0) { out.write(TAG, 0, match); match = 0; if (c == TAG[0]) { match = 1; continue; } }
                                out.write(c);
                            }
                        }
                        emit(out);
                    }
                }
            } catch (IOException ignored) { }
            synchronized (this) { busy = false; prompts++; notifyAll(); }
        }

        /** The console host asks the terminal for its private keyboard protocol; the panels need the usual one. */
        private static final String[] PRIVATE = {"\033[?9001h", "\033[?1004h"};

        private static void plain(ByteArrayOutputStream o) {
            String s = o.toString(StandardCharsets.ISO_8859_1), r = s;
            for (String x : PRIVATE) r = r.replace(x, "");
            if (r.length() != s.length()) { o.reset(); o.writeBytes(r.getBytes(StandardCharsets.ISO_8859_1)); }
        }

        private void emit(ByteArrayOutputStream o) throws IOException {
            if (o.size() == 0) return;
            if (Config.WINDOWS) plain(o);
            if (!swallow) {
                if (fg) Ui.term.writeRaw(o.toByteArray(), 0, o.size());
                else if (back.size() < 1 << 20) back.write(o.toByteArray());
            }
            o.reset();
        }

        private synchronized boolean await(int after, long ms) {
            long end = System.currentTimeMillis() + ms;
            while (prompts <= after && p.isAlive()) {
                long left = end - System.currentTimeMillis();
                if (left <= 0) return false;
                try { wait(left); } catch (InterruptedException e) { return false; }
            }
            return p.isAlive();
        }

        private void sync(File dir) throws IOException {
            if (busy || (Config.WINDOWS ? dir.getPath().equalsIgnoreCase(cwd) : dir.getPath().equals(cwd))) return;
            int at;
            if (Config.WINDOWS) {
                // the console host redraws with absolute positions, so its output must never be dropped
                synchronized (this) { at = prompts; }
                send((shell.equals("cmd") ? "cd /d \"" + dir.getPath() + "\"" : "Set-Location -LiteralPath '" + dir.getPath().replace("'", "''") + "'") + "\r");
                await(at, 5000);
                return;
            }
            synchronized (this) { at = prompts; swallow = true; back.reset(); }
            send(" cd " + (shell.equals("fish") ? "" : "-- ") + quote(dir.getPath()) + "\n");
            await(at, 3000);
            synchronized (this) { swallow = false; }
        }

        private void foreground(boolean on) throws IOException {
            synchronized (this) {
                fg = on;
                if (on && first && Config.WINDOWS) Ui.term.write("\r\n".repeat(Ui.term.height()));   // the console host starts by clearing its screen
                if (on) first = false;
                if (on) { Ui.term.writeRaw(back.toByteArray(), 0, back.size()); back.reset(); }
            }
        }

        String exec(String cmd, File dir) { return session(cmd, dir); }
        String toggle(File dir) { return session(null, dir); }

        private String session(String cmd, File dir) {
            Term t = Ui.term;
            String start = dir.getPath();
            t.leave(false);
            try {
                WinSize size = new WinSize(t.width(), t.height());
                if (!size.equals(p.getWinSize())) p.setWinSize(size);
                if (typed && !busy && (cmd != null || !dir.getPath().equals(cwd))) {   // forget a half typed command
                    send(Config.WINDOWS ? "\033" : "\005\025");
                    Thread.sleep(Config.WINDOWS ? 60 : 0);
                    typed = false;
                }
                sync(dir);
                Thread.sleep(30);                                 // let the prompt text arrive first
                foreground(true);
                int at;
                synchronized (this) { at = prompts; }
                if (cmd != null) { busy = true; send(cmd + (Config.WINDOWS ? "\r" : "\n")); }
                byte[] b = new byte[4096];
                int w = t.width(), h = t.height();
                while (p.isAlive()) {
                    int n = t.readBytes(b);
                    int stop = -1;
                    for (int i = 0; i < n; i++) if (b[i] == 15) { stop = i; break; }
                    if (n > 0) {
                        int len = stop >= 0 ? stop : n;
                        if (len > 0) { in.write(b, 0, len); in.flush(); }
                        for (int i = 0; i < len; i++) if (b[i] == '\r') { typed = false; if (cmd == null) busy = true; } else if (cmd == null) typed = true;
                    }
                    if (stop >= 0) break;
                    if (t.width() != w || t.height() != h) { w = t.width(); h = t.height(); p.setWinSize(new WinSize(w, h)); }
                    synchronized (this) {
                        if (cmd != null && prompts > at) {
                            if (Config.str("pause_after_run", "never").equals("always")) { wait(60); while (t.readBytes(b) == 0 && p.isAlive()) { } }
                            else if (Config.WINDOWS) wait(60);        // text is rendered a little later than the marker
                            break;
                        }
                    }
                }
                foreground(false);
            } catch (IOException e) { Ui.post(() -> Msg.error("Subshell: " + e.getMessage())); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            finally { t.enter(); Ui.repaint(); }
            return cwd.isEmpty() || cwd.equals(start) || !p.isAlive() ? null : cwd;
        }
    }
}
