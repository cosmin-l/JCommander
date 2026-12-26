package commander.tui;

import commander.Config;
import java.io.*;
import java.nio.charset.StandardCharsets;
import org.jline.terminal.*;
import org.jline.utils.NonBlockingReader;

/**
 * Raw terminal device. On Unix the keyboard is read directly from /dev/tty with timed reads, so no
 * background thread competes with child processes for input. On Windows JLine translates console events.
 */
public final class Term {
    private final Terminal t;
    private final Attributes saved;
    private final InputStream tty;
    private NonBlockingReader reader;
    private WinConsole win;
    private final OutputStream out;
    public boolean mouse = true;
    private boolean active;

    public Term() throws IOException {
        java.util.logging.Logger.getLogger("org.jline").setLevel(java.util.logging.Level.OFF);
        t = TerminalBuilder.builder().system(true).dumb(false).nativeSignals(true)
                .signalHandler(s -> { }).encoding(StandardCharsets.UTF_8).paused(Config.WINDOWS).build();
        saved = t.getAttributes();
        tty = Config.WINDOWS ? null : new FileInputStream("/dev/tty");
        out = t.output();
        if (Config.WINDOWS) {
            try { win = new WinConsole(); if (!win.raw()) win = null; } catch (RuntimeException | LinkageError e) { win = null; }
            if (win == null) reader = t.reader();            // old consoles: JLine translates the keys it knows
        }
    }

    /** True if the keyboard delivers plain terminal sequences that can be passed on to a subshell. */
    public boolean canForward() { return !Config.WINDOWS || win != null; }

    public int width() { int w = t.getWidth(); return w <= 0 ? 80 : w; }
    public int height() { int h = t.getHeight(); return h <= 0 ? 24 : h; }

    public void write(String s) {
        if (Config.WINDOWS) { t.writer().write(s); t.writer().flush(); }
        else try { out.write(s.getBytes(StandardCharsets.UTF_8)); out.flush(); } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    public void writeRaw(byte[] b, int off, int len) throws IOException { out.write(b, off, len); out.flush(); }

    public void raw() {
        t.enterRawMode();
        Attributes a = new Attributes(t.getAttributes());
        a.setLocalFlag(Attributes.LocalFlag.ISIG, false);
        a.setLocalFlag(Attributes.LocalFlag.IEXTEN, false);
        a.setInputFlag(Attributes.InputFlag.IXON, false);
        a.setInputFlag(Attributes.InputFlag.ICRNL, false);
        a.setControlChar(Attributes.ControlChar.VMIN, 0);
        a.setControlChar(Attributes.ControlChar.VTIME, 1);
        t.setAttributes(a);
        if (win != null) win.raw();
    }

    /** Switches to the full screen application mode. */
    public void enter() {
        if (active) return;
        active = true;
        resume();
        raw();
        write("\033[?1049h\033[?7l\033[?2004h\033[0m\033[2J");
        mouse(mouse);
    }

    /** JLine's own reader thread must not run when the console is read directly. */
    private void resume() { if (win == null) try { t.resume(); } catch (UnsupportedOperationException ignored) { } }

    private void mouse(boolean on) {
        if (Config.WINDOWS && win == null) t.trackMouse(on ? Terminal.MouseTracking.Button : Terminal.MouseTracking.Off);
        else write(on ? "\033[?1000h\033[?1002h\033[?1006h" : "\033[?1006l\033[?1002l\033[?1000l");
    }

    /** Returns to the normal screen; when cooked is set the original line discipline is restored too. */
    public void leave(boolean cooked) {
        if (!active) return;
        active = false;
        mouse(false);
        write("\033[0m\033[?2004l\033[?7h\033[?25h\033[?1049l");
        if (cooked) cook();
    }

    public void cook() {
        t.setAttributes(saved);
        try { if (win == null && t.canPauseResume()) t.pause(true); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    public void uncook() {
        resume();
        raw();
    }

    private final byte[] buf = new byte[4096];
    private int pos, len;

    private int readByte(int timeoutMs) throws IOException {
        long end = System.nanoTime() + timeoutMs * 1_000_000L;
        while (pos >= len) {
            pos = len = 0;                                     // consumed bytes must never be seen again
            if (timeoutMs < 100 && tty.available() == 0) {     // finer granularity than VTIME offers
                if (System.nanoTime() >= end) { len = 0; return -2; }
                try { Thread.sleep(2); } catch (InterruptedException e) { return -2; }
                continue;
            }
            len = Math.max(0, tty.read(buf));
            if (len == 0 && System.nanoTime() >= end) return -2;
        }
        return buf[pos++] & 255;
    }

    public int read(int timeoutMs) throws IOException {
        if (Config.WINDOWS) {
            int c = win != null ? win.read(timeoutMs) : reader.read(Math.max(1, timeoutMs));
            if (c >= 0xD800 && c < 0xDC00) {
                int d = win != null ? win.read(50) : reader.read(50L);
                if (d >= 0xDC00 && d < 0xE000) return Character.toCodePoint((char) c, (char) d);
            }
            return c;
        }
        int b = readByte(timeoutMs);
        if (b < 0x80) return b;
        int n = b >= 0xF0 ? 3 : b >= 0xE0 ? 2 : b >= 0xC0 ? 1 : 0;
        int cp = n == 0 ? 0xFFFD : b & (0x3F >> n);
        while (n-- > 0) { int c = readByte(50); if (c < 0) return 0xFFFD; cp = cp << 6 | c & 0x3F; }
        return cp;
    }

    /** Raw bytes for forwarding to a subshell. Returns 0 when nothing arrived. */
    public int readBytes(byte[] b) throws IOException {
        if (win != null) {
            StringBuilder sb = new StringBuilder();
            int c = read(50);
            while (c >= 0) { sb.appendCodePoint(c); if (!win.pending() || sb.length() * 4 > b.length - 8) break; c = read(0); }
            byte[] r = sb.toString().getBytes(StandardCharsets.UTF_8);
            System.arraycopy(r, 0, b, 0, r.length);
            return r.length;
        }
        if (pos < len) { int n = Math.min(b.length, len - pos); System.arraycopy(buf, pos, b, 0, n); pos += n; return n; }
        return Math.max(0, tty.read(b));
    }

    public void close() {
        leave(true);
        t.setAttributes(saved);
        try { t.close(); } catch (IOException ignored) { }
    }
}
