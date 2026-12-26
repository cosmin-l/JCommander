package commander.tui;

import com.sun.jna.*;
import com.sun.jna.ptr.IntByReference;
import java.io.IOException;

/**
 * Keyboard input of a Windows console in virtual terminal mode: every key arrives as the same escape
 * sequence a Unix terminal would send, including all modifiers. Also gives access to the clipboard.
 */
final class WinConsole {
    private static final int VT_INPUT = 0x200, WINDOW_INPUT = 8, EXTENDED = 0x80, KEY_EVENT = 1, WAIT_TIMEOUT = 0x102, VK_MENU = 0x12;
    private static final NativeLibrary K = NativeLibrary.getInstance("kernel32"), U = NativeLibrary.getInstance("user32");

    private final Pointer in = (Pointer) K.getFunction("GetStdHandle").invoke(Pointer.class, new Object[]{-10});
    private final Memory rec = new Memory(20 * 64);
    private final StringBuilder queue = new StringBuilder();
    private int at;

    private static int call(NativeLibrary l, String f, Object... a) { return l.getFunction(f).invokeInt(a); }

    /** Returns false if this Windows version has no virtual terminal input. */
    boolean raw() { return call(K, "SetConsoleMode", in, VT_INPUT | WINDOW_INPUT | EXTENDED) != 0; }

    /** Next UTF-16 unit, or -2 after the timeout. */
    int read(int ms) throws IOException {
        long end = System.nanoTime() + ms * 1_000_000L;
        while (at >= queue.length()) {
            queue.setLength(0); at = 0;
            int left = (int) Math.max(0, (end - System.nanoTime() + 999_999) / 1_000_000), r = call(K, "WaitForSingleObject", in, left);
            if (r == WAIT_TIMEOUT) return -2;
            if (r != 0) throw new IOException("terminal closed");
            fill();
        }
        return queue.charAt(at++);
    }

    boolean pending() { return at < queue.length(); }

    private void fill() throws IOException {
        IntByReference n = new IntByReference();
        if (call(K, "ReadConsoleInputW", in, rec, 64, n) == 0) throw new IOException("terminal closed");
        for (int i = 0; i < n.getValue(); i++) {
            int o = i * 20;
            if (rec.getShort(o) != KEY_EVENT) continue;
            boolean down = rec.getInt(o + 4) != 0;
            int vk = rec.getShort(o + 10) & 0xffff;
            char c = rec.getChar(o + 14);
            int state = rec.getInt(o + 16), count = Math.max(1, rec.getShort(o + 8));
            if (!down && !(vk == VK_MENU && c != 0)) continue;                      // Alt + digits ends with a key release
            if (c == 0 && !(vk == 0 || (vk == 0x20 || vk == '2') && (state & 0xC) != 0)) continue;   // a lone modifier
            while (count-- > 0) if (c == '\n') queue.append("\033[13;5u"); else queue.append(c);
        }
    }

    // ---- clipboard ----

    private static boolean open() {
        for (int i = 0; i < 10; i++) {
            if (call(U, "OpenClipboard", Pointer.NULL) != 0) return true;
            try { Thread.sleep(10); } catch (InterruptedException e) { return false; }
        }
        return false;
    }

    static String clipboard() {
        if (!open()) return null;
        try {
            Pointer h = (Pointer) U.getFunction("GetClipboardData").invoke(Pointer.class, new Object[]{13});
            if (h == null) return null;
            Pointer p = (Pointer) K.getFunction("GlobalLock").invoke(Pointer.class, new Object[]{h});
            if (p == null) return null;
            try { return p.getWideString(0); } finally { call(K, "GlobalUnlock", h); }
        } finally { call(U, "CloseClipboard"); }
    }

    static boolean clipboard(String s) {
        if (!open()) return false;
        try {
            call(U, "EmptyClipboard");
            Pointer h = (Pointer) K.getFunction("GlobalAlloc").invoke(Pointer.class, new Object[]{2, new BaseTSD_SIZE_T((s.length() + 1) * 2L)});
            if (h == null) return false;
            Pointer p = (Pointer) K.getFunction("GlobalLock").invoke(Pointer.class, new Object[]{h});
            p.setWideString(0, s);
            call(K, "GlobalUnlock", h);
            return U.getFunction("SetClipboardData").invoke(Pointer.class, new Object[]{13, h}) != null;
        } finally { call(U, "CloseClipboard"); }
    }

    /** Pointer-sized integer. */
    public static final class BaseTSD_SIZE_T extends IntegerType {
        public BaseTSD_SIZE_T() { this(0); }
        public BaseTSD_SIZE_T(long v) { super(Native.SIZE_T_SIZE, v, true); }
    }
}
