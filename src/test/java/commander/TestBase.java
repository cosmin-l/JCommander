package commander;

import commander.tui.*;
import commander.vfs.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.*;

/** Prepares the UI without a terminal; dialogs are answered with injected keys. */
abstract class TestBase {
    @BeforeEach void ui() { Ui.thread = Thread.currentThread(); Ui.reset(); Skin.load("slate"); Keymap.load(); Ui.scr.resize(100, 30); }

    static void type(String s) { for (char c : s.toCharArray()) Ui.inject.add(c == '\n' ? Key.of("enter") : Key.chr(c)); }
    static void press(String... k) { for (String s : k) Ui.inject.add(Key.of(s)); }
    static void put(VPath p, String s) throws IOException { try (OutputStream o = p.write()) { o.write(s.getBytes(StandardCharsets.UTF_8)); } }
    static String get(VPath p) throws IOException { try (InputStream i = p.read()) { return new String(i.readAllBytes(), StandardCharsets.UTF_8); } }
    static String screen() { Ui.draw(); StringBuilder sb = new StringBuilder(); for (int y = 0; y < Ui.scr.h; y++) sb.append(Ui.scr.row(y)).append('\n'); return sb.toString(); }
}
