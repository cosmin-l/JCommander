package commander;

import static org.junit.jupiter.api.Assertions.*;

import commander.app.*;
import commander.edit.*;
import commander.edit.Buffer;
import commander.tui.*;
import commander.vfs.*;
import commander.view.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class CoreTest extends TestBase {
    private static List<String> keys(String in) throws Exception {
        int[] c = in.codePoints().toArray(), i = {0};
        KeyDecoder d = new KeyDecoder(t -> i[0] < c.length ? c[i[0]++] : -2);
        List<String> r = new ArrayList<>();
        for (Key k; i[0] < c.length; ) if ((k = d.read(1)) != null) r.add(k.name() + (k.text() == null ? "" : "=" + k.text()) + (k.isMouse() ? "@" + k.x() + "," + k.y() : ""));
        return r;
    }

    @Test void decodesKeys() throws Exception {
        assertEquals(List.of("a", "ctrl-x", "enter", "tab", "backspace", "ctrl-space", "ctrl-\\"), keys("a\u0018\r\t\u007f\0\u001c"));
        assertEquals(List.of("up", "f1", "f5", "shift-f3", "ctrl-left", "shift-f6", "shift-tab", "delete"), keys("\033[A\033OP\033[15~\033[1;2R\033[1;5D\033[17;2~\033[Z\033[3~"));
        assertEquals(List.of("alt-x", "alt-enter", "f3", "f10", "esc"), keys("\033x\033\r\0333\0330\033"));
        assertEquals(List.of("mouse-down@4,2", "mouse-up@4,2", "wheel-down@0,0"), keys("\033[<0;5;3M\033[<0;5;3m\033[<65;1;1M"));
        assertEquals(List.of("paste=x\ny", "z"), keys("\033[200~x\r\ny\033[201~z"));
    }

    @Test void masks() {
        assertEquals("a.bak", Mask.rename("a.txt", "*.txt", true, "*.bak"));
        assertNull(Mask.rename("a.c", "*.txt", true, "*"));
        assertEquals("Hello.TXT", Mask.rename("hello.txt", "*.*", true, "\\u*.\\U*"));
        assertEquals("b-a", Mask.rename("a-b", "^(.)-(.)$", false, "\\2-\\1"));
        assertTrue(Mask.compile("*.{c,h};Make*", true, true).matcher("Makefile").find());
        assertFalse(Mask.compile("*.c", true, true).matcher("a.cpp").find());
        assertTrue(Mask.compile("[!a]?.x", true, true).matcher("bc.x").find());
    }

    @Test void bufferUndoRestoresEveryStep() {
        Buffer b = new Buffer();
        Random r = new Random(7);
        List<String> states = new ArrayList<>();
        b.load("alpha\nbeta\ngamma\n");
        for (int i = 0; i < 300; i++) {
            states.add(b.all());
            b.step();
            Buffer.Pos p = b.clamp(new Buffer.Pos(r.nextInt(b.count()), r.nextInt(8))), q = b.clamp(new Buffer.Pos(p.line() + r.nextInt(3), r.nextInt(8)));
            String ins = new String[]{"", "x", "\n", "one\ntwo", "\n\n"}[r.nextInt(5)];
            if (ins.isEmpty() && b.text(p, q).isEmpty()) states.remove(states.size() - 1);
            b.cursor = b.replace(p, q, ins);
        }
        String end = b.all();
        for (int i = states.size() - 1; i >= 0; i--) { assertTrue(b.undo()); assertEquals(states.get(i), b.all()); }
        assertFalse(b.modified());
        while (b.redo()) { }
        assertEquals(end, b.all());
    }

    @Test void diffScriptsAreCorrect() {
        Random r = new Random(3);
        for (int n = 0; n < 500; n++) {
            List<String> a = new ArrayList<>(), b = new ArrayList<>();
            for (int i = r.nextInt(12); i > 0; i--) a.add("" + r.nextInt(4));
            for (int i = r.nextInt(12); i > 0; i--) b.add("" + r.nextInt(4));
            List<String> out = new ArrayList<>();
            int at = 0;
            for (Myers.Hunk h : Myers.diff(a, b)) { out.addAll(a.subList(at, h.a1())); assertEquals(out.size(), h.b1()); out.addAll(b.subList(h.b1(), h.b2())); at = h.a2(); }
            out.addAll(a.subList(at, a.size()));
            assertEquals(b, out);
        }
        assertEquals(1, Myers.diff(List.of("a", "b", "c"), List.of("a", "x", "c")).size());
    }

    @Test void parsesListings() {
        Entry e = LsParser.parse("drwxr-sr-x  3 root staff 4096 2024-03-01 12:30:15.123 +0100 my dir");
        assertEquals("my dir", e.name); assertTrue(e.isDir()); assertEquals(02755, e.mode & 07777);
        e = LsParser.parse("lrwxrwxrwx 1 a b 5 Jan  7 2020 x y -> z");
        assertEquals("x y", e.name); assertEquals("z", e.link);
        e = LsParser.parse("-rw-r--r-- 1 1000 1000 77 02-24-2021 08:01 f.txt");
        assertEquals(77, e.size); assertEquals("f.txt", e.name);
        assertNull(LsParser.parse("total 12"));
    }

    @Test void highlightsJava() {
        Syntax s = Syntax.detect("X.java", "");
        assertEquals("Java", s.name);
        String l = "int a = 42; /* c";
        byte[] o = new byte[l.length()];
        assertNotEquals(0, s.line(l, 0, o));
        assertEquals(Syntax.TYPE, o[0]); assertEquals(Syntax.NUMBER, o[8]); assertEquals(Syntax.COMMENT, o[12]);
        assertEquals("Shell", Syntax.detect("run", "#!/bin/bash").name);
        assertEquals("Python", Syntax.detect("x.py", "").name);
        for (Syntax x : Syntax.languages()) assertDoesNotThrow(() -> x.line("a \"b\\\" 'c' # $x {1} <a>", 0, new byte[24]), x.name);
    }

    @Test void viewerSearchesAndScrolls() {
        StringBuilder t = new StringBuilder();
        for (int i = 1; i <= 2000; i++) t.append("row ").append(i).append(i == 1500 ? " Žluťoučký needle" : "").append('\n');
        Viewer v = new Viewer(null, "t", Source.of(t.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)), false);
        Ui.open(v);
        assertTrue(screen().contains("row 28"));
        type("NEEDLE\n");
        v.action("Search");
        assertTrue(screen().contains("row 1500 Žluťoučký needle"));
        v.handle(Key.of("end"));
        assertTrue(screen().contains("row 2000"));
        v.handle(Key.of("home")); v.handle(Key.of("pgdn")); v.handle(Key.of("up"));
        assertTrue(screen().contains("row 27\n") || screen().contains("row 27 "));
        v.handle(Key.of("f4"));
        assertTrue(screen().contains("00000000") || screen().contains("72 6F 77"));
    }

    @Test void allSkinsAndDialogsRender() {
        for (String s : Skin.BUILTIN) {
            Skin.load(s);
            assertEquals(s, Skin.name);
            press("esc");
            assertEquals(-1, Msg.query("Title", "Some text", true, "&Yes", "&No"));
        }
    }

    @Test void helpPagesFitAndLinksResolve() {
        String t = Ini.resource("help.txt");
        Set<String> ids = new HashSet<>();
        for (String l : t.split("\r?\n")) if (l.startsWith("[[")) ids.add(l.substring(2, l.indexOf("]]")));
        var m = java.util.regex.Pattern.compile("\\{[^|}]+\\|([^}]+)}").matcher(t);
        while (m.find()) assertTrue(ids.contains(m.group(1)), m.group());
        for (String l : t.split("\r?\n")) assertTrue(l.replaceAll("\\{([^|}]+)\\|[^}]+}", "$1").length() <= 74, l);
    }

    /** Every action named in the key map must be handled by its view. */
    @Test void keymapActionsExist() throws Exception {
        String src = "";
        for (String f : List.of("app/FileManager", "view/Viewer", "edit/Editor", "view/DiffView")) src += java.nio.file.Files.readString(java.nio.file.Path.of("src/main/java/commander/" + f + ".java"));
        for (var s : Ini.parse(Ini.resource("keymap.ini")).sections.values()) for (String a : s.keySet()) assertTrue(src.contains("\"" + a + "\""), a);
    }
}
