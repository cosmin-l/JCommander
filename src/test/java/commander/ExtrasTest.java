package commander;

import static org.junit.jupiter.api.Assertions.*;

import commander.app.*;
import commander.edit.*;
import commander.tui.*;
import commander.vfs.*;
import java.io.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

/** Undelete, text file systems, git, editor windows, macros, tags, wrapping and the panel options. */
class ExtrasTest extends TestBase {
    @TempDir Path tmp;
    VPath dir;
    @BeforeEach void start() { dir = VPath.local(tmp); Config.ini.sections.clear(); FileManager.fm = null; }
    @AfterEach void done() { VfsManager.closeAll(); Config.ini.sections.clear(); FileManager.fm = null; }

    private static List<String> names(VPath d) throws IOException { List<String> r = new ArrayList<>(); for (Entry e : d.list()) r.add(e.name); Collections.sort(r); return r; }
    private Editor edit(String name, String text) throws IOException { put(dir.child(name), text); return Editor.open(dir.child(name), 0); }
    private static void keys(Editor e, String... k) { for (String s : k) { e.handle(Key.of(s)); drain(); } }
    /** Runs injected keys like the main loop does. */
    private static void drain() { while (!Ui.inject.isEmpty()) Ui.active().handle(Ui.inject.poll()); }

    @Test void undeletesFromExt2Image() throws Exception {
        try (InputStream i = new GZIPInputStream(getClass().getResourceAsStream("undel.img.gz"))) { Files.copy(i, tmp.resolve("e.img")); }
        VPath u = VfsManager.resolve(dir, "undel://e.img");
        assertEquals(List.of("inode-12", "inode-13"), names(u));
        StringBuilder all = new StringBuilder();
        for (int i = 1; i <= 60000; i++) all.append(i).append('\n');
        assertEquals(all.toString(), get(u.child("inode-12")), "direct, single and double indirect blocks");
        assertEquals("small secret\n", get(u.child("inode-13")));
        assertEquals(u.child("inode-13"), VfsManager.resolve(dir, u.child("inode-13").toString()));
        assertThrows(IOException.class, () -> put(u.child("x"), "no"));
        put(dir.child("no.img"), "x".repeat(5000));
        assertThrows(IOException.class, () -> VfsManager.resolve(dir, "undel://no.img"));
    }

    @Test void patchesListTheirFiles() throws Exception {
        String a = "diff --git a/src/A.java b/src/A.java\nindex 1..2 100644\n--- a/src/A.java\n+++ b/src/A.java\n@@ -1,2 +1,2 @@\n one\n--- looks like a header\n+++ but is text\n";
        String b = "diff --git a/gone.txt b/gone.txt\ndeleted file mode 100644\n--- a/gone.txt\n+++ /dev/null\n@@ -1 +0,0 @@\n-x\n";
        put(dir.child("p.patch"), a + b);
        VPath p = VfsManager.enter(dir.child("p.patch"));
        assertEquals(List.of("gone.txt.diff", "src"), names(p));
        assertEquals(a, get(p.child("src").child("A.java.diff")));
        assertEquals(b, get(p.child("gone.txt.diff")));
        String c = "--- old/x.c\t2020-01-01 00:00:00\n+++ new/x.c\t2020-01-02 00:00:00\n@@ -1 +1 @@\n-a\n+b\n", d = "--- old/y.c\n+++ new/y.c\n@@ -1 +1 @@\n-a\n+b\n";
        put(dir.child("q.diff"), c + d);
        VPath q = VfsManager.enter(dir.child("q.diff")).child("new");
        assertEquals(c, get(q.child("x.c.diff")));
        assertEquals(d, get(q.child("y.c.diff")));
    }

    @Test void mailboxesAndListings() throws Exception {
        String m1 = "From a@b Mon Jan  1 00:00:00 2024\nSubject: =?UTF-8?B?w5xiZXI=?= us\nDate: Mon, 1 Jan 2024 10:00:00 +0000\n\nHi\nFrom here on text\n\n", m2 = "From c@d Mon Jan  1 00:00:00 2024\nsubject: a/b\n\nBye\n";
        put(dir.child("in.mbox"), m1 + m2);
        VPath m = VfsManager.enter(dir.child("in.mbox"));
        assertEquals(List.of("00001_Über us", "00002_a_b"), names(m));
        assertEquals(m1, get(m.child("00001_Über us")));
        assertEquals(1704103200000L, m.child("00001_Über us").stat(true).mtime);
        put(dir.child("x.ls-lR"), ".:\ntotal 4\ndrwxr-xr-x 2 u g 4096 Jan  1  2024 sub\n-rw-r--r-- 1 u g 5 Jan  1  2024 real.txt\n\n./sub:\ntotal 0\n-rw-r--r-- 1 u g 77 Jan  1  2024 deep\n");
        put(dir.child("real.txt"), "12345");
        VPath l = VfsManager.enter(dir.child("x.ls-lR"));
        assertEquals(List.of("real.txt", "sub"), names(l));
        assertEquals(77, l.child("sub").child("deep").stat(true).size);
        assertEquals("12345", get(l.child("real.txt")));
    }

    @Test void gitRevisions() throws Exception {
        Assumptions.assumeTrue(ExternalFs.which("git") != null);
        put(dir.child("f.txt"), "first\n");
        for (String c : List.of("init -q", "add f.txt", "-c user.name=t -c user.email=t@example.org -c commit.gpgsign=false -c core.autocrlf=false commit -q -m one")) {
            List<String> l = new ArrayList<>(List.of("git"));
            l.addAll(List.of(c.split(" ")));
            assertEquals(0, new ProcessBuilder(l).directory(tmp.toFile()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor(), c);
        }
        put(dir.child("f.txt"), "second\n");
        VPath g = VfsManager.resolve(dir, "gitfs://HEAD");
        assertEquals("first\n", get(g.child("f.txt")));
        assertEquals(g.child("f.txt"), VfsManager.resolve(VPath.local(tmp.getParent()), g.child("f.txt").toString()), "the shown path can be opened from anywhere");
        assertThrows(IOException.class, () -> VfsManager.resolve(dir, "gitfs://nonsense"));
    }

    @Test void zipNamesCanBeDecodedAgain() throws Exception {
        try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(tmp.resolve("k.zip")), Charset.forName("IBM866"))) { z.putNextEntry(new ZipEntry("Привет.txt")); z.write('x'); z.closeEntry(); }
        VPath z = VfsManager.enter(dir.child("k.zip"));
        assertNotEquals(List.of("Привет.txt"), names(z));
        z.fs().names(Charset.forName("IBM866"));
        assertEquals(List.of("Привет.txt"), names(z));
        assertEquals("x", get(z.child("Привет.txt")));
    }

    @Test void unusedArchivesAreClosed() throws Exception {
        for (String n : List.of("a.zip", "b.zip")) try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(tmp.resolve(n)))) { z.putNextEntry(new ZipEntry("f")); z.write('x'); }
        VPath a = VfsManager.enter(dir.child("a.zip")), b = VfsManager.enter(dir.child("b.zip"));
        VfsManager.expire(List.of(a.fs()), 1);
        Thread.sleep(1100);
        VfsManager.expire(List.of(a.fs()), 1);
        assertSame(a.fs(), VfsManager.enter(dir.child("a.zip")).fs());
        assertNotSame(b.fs(), VfsManager.enter(dir.child("b.zip")).fs());
    }

    @Test void editorWindows() throws Exception {
        Editor a = edit("one.txt", "first file"), b = edit("two.txt", "second file");
        assertTrue(screen().contains("second file") && !screen().contains("first file"));
        a.action("WindowFullscreen"); b.action("WindowFullscreen");
        assertTrue(screen().contains("one.txt") && screen().contains("[^][X]") && screen().contains("second file"));
        b.action("WindowMove");
        for (int i = 0; i < 9; i++) keys(b, "down");
        keys(b, "ctrl-right", "ctrl-right", "enter");
        String s = screen();
        assertTrue(s.contains("first file") && s.contains("second file"), s);
        keys(b, "End".toLowerCase());
        type("!"); drain();
        assertEquals("second file!", b.buffer().all());
        b.action("WindowNext");
        assertSame(a, Ui.active());
        a.action("WindowPrev");
        assertSame(b, Ui.active());
        b.action("Undo"); b.action("Save");
        b.action("Quit");
        assertSame(a, Ui.active());
        assertTrue(screen().contains("first file"));
    }

    @Test void editorWindowMouse() throws Exception {
        Editor a = edit("m.txt", "abc\ndef");
        a.action("WindowFullscreen");
        String[] r = screen().split("\n");
        int y = 0;
        while (!r[y].contains("[^][X]")) y++;
        int x = r[y].indexOf("[^][X]");
        a.handle(Key.mouse("mouse-down", 10, y)); a.handle(Key.mouse("mouse-drag", 15, y + 3)); a.handle(Key.mouse("mouse-up", 15, y + 3));
        r = screen().split("\n");
        assertEquals(x + 5, r[y + 3].indexOf("[^][X]"));
        int tx = r[y + 5].indexOf("def");
        a.handle(Key.mouse("mouse-down", tx + 1, y + 5)); a.handle(Key.mouse("mouse-up", tx + 1, y + 5));
        a.handle(Key.chr('X'));
        assertEquals("abc\ndXef", a.buffer().all());
        a.handle(Key.mouse("mouse-down", x + 5 + 1, y + 3));
        assertFalse(screen().contains("[^][X]"), "full screen again");
    }

    @Test void macrosAreBoundToKeys() throws Exception {
        Editor e = edit("mac.txt", "a\nb\nc");
        e.action("MacroRecord");
        for (String k : List.of("home")) keys(e, k);
        e.handle(Key.chr('-')); e.handle(Key.chr(' '));
        keys(e, "down");
        press("alt-z");
        e.handle(Key.of("ctrl-r"));
        keys(e, "alt-z");
        assertEquals("- a\n- b\nc", e.buffer().all());
        assertEquals("home U45 U32 down", Config.ini.get("editor_macros", "alt-z", ""));
        press("enter");
        e.action("MacroDelete");
        keys(e, "alt-z");
        assertEquals("- a\n- b\nc", e.buffer().all());
    }

    @Test void paragraphsWrapWhileTyping() throws Exception {
        Config.set("wrap_mode", "dynamic"); Config.set("word_wrap_col", 20);
        Editor e = edit("w.txt", "");
        for (String w : "one two three four five six seven eight nine ten".split(" ")) { for (char c : (w + " ").toCharArray()) e.handle(Key.chr(c)); }
        for (String l : e.buffer().all().split("\n")) assertTrue(l.stripTrailing().length() <= 20, l);
        assertEquals("one two three four five six seven eight nine ten", e.buffer().all().replaceAll("\\s+", " ").strip());
        keys(e, "ctrl-home");
        for (char c : "zero ".toCharArray()) e.handle(Key.chr(c));
        assertEquals("zero one two three four five six seven eight nine ten", e.buffer().all().replaceAll("\\s+", " ").strip());
        for (String l : e.buffer().all().split("\n")) assertTrue(l.stripTrailing().length() <= 20, l);
    }

    @Test void cursorMovesBeyondTheLineEnd() throws Exception {
        Config.set("cursor_beyond", "true");
        Editor e = edit("v.txt", "abcdef\nx\nabcdef");
        keys(e, "end", "down");
        e.handle(Key.chr('!'));
        assertEquals("abcdef\nx     !\nabcdef", e.buffer().all());
    }

    @Test void tagsOfBothKinds() throws Exception {
        put(dir.child("lib.c"), "int other;\nint target(void) {\n}\n");
        Path sub = Files.createDirectories(tmp.resolve("e"));
        put(VPath.local(sub).child("lib.c"), "int other;\nint target(void) {\n}\n");
        put(dir.child("tags"), "target\tlib.c\t/^int target(void) {$/;\"\tf\n");
        put(VPath.local(sub).child("TAGS"), "\f\nlib.c,20\nint target(\177target\0012,11\n");
        for (VPath d : List.of(dir, VPath.local(sub))) {
            put(d.child("use.c"), "target();\n");
            Editor e = Editor.open(d.child("use.c"), 0);
            e.action("FindDefinition");
            Editor l = (Editor) Ui.active();
            assertNotSame(e, l);
            assertEquals(1, l.buffer().cursor.line());
            l.action("TagBack");
            assertSame(e, Ui.active());
            e.action("TagForward");
            assertSame(l, Ui.active());
            assertEquals(1, l.buffer().cursor.line());
        }
    }

    @Test void editorMenuWorksWithoutPanels() throws Exception {
        Files.createDirectories(Config.dir);
        Path menu = Config.file("menu.editor");
        try {
            Files.writeString(menu, "a       Test\n        echo %y-%l>%b\n");
            Editor e = edit("X.java", "old\nrest");
            keys(e, "f3", "end", "f3");
            press("enter");
            e.action("UserMenu");
            assertTrue(e.buffer().all().toLowerCase().contains("java-1") && e.buffer().all().endsWith("rest") && !e.buffer().all().contains("old"), e.buffer().all());
        } finally { Files.deleteIfExists(menu); }
    }

    @Test void askBeforeSavingWithoutLineBreak() throws Exception {
        Config.set("check_newline", "true");
        Editor e = edit("n.txt", "abc");
        press("enter");
        e.action("Save");
        assertEquals("abc" + System.lineSeparator(), get(dir.child("n.txt")));
    }

    @Test void safeOverwriteAndEmptySources() throws Exception {
        VPath s = VPath.local(Files.createDirectories(tmp.resolve("s"))), d = VPath.local(Files.createDirectories(tmp.resolve("d")));
        Config.set("safe_overwrite", "true"); Config.set("confirm_overwrite", "false");
        put(s.child("a"), "new"); put(d.child("a"), "old contents");
        FileJob j = new FileJob(FileJob.Kind.COPY, List.of(s.child("a")));
        j.target(d, "*", true, "*");
        j.run();
        assertEquals("new", get(d.child("a")));
        assertEquals(List.of("a"), names(d), "no temporary file is left");
    }

    @Test void miniStatusHeaderAndHistory() throws Exception {
        put(dir.child("big"), "x".repeat(500)); put(dir.child("small"), "x");
        FileManager m = new FileManager(dir, dir);
        Ui.open(m);
        Panel p = m.active();
        p.miniFormat = "name | size:7";
        m.handle(Key.of("down"));
        assertTrue(screen().contains("big") && screen().matches("(?s).*big +│ +500.*"), screen());
        String[] r = screen().split("\n");
        int y = 0;
        while (!r[y].contains("Size")) y++;
        int x = r[y].indexOf("Size");
        m.handle(Key.mouse("mouse-down", x, y));
        assertEquals("size", p.sort);
        screen();
        m.handle(Key.mouse("mouse-down", x, y));
        assertTrue(p.reverse);
        edit("big", "z").action("Quit");
        assertTrue(Config.history("files").contains("E " + dir.child("big")));
    }

    @Test void diffGoesToLineAndChangesEncoding() throws Exception {
        StringBuilder a = new StringBuilder();
        for (int i = 1; i <= 300; i++) a.append("line ").append(i).append('\n');
        Files.write(tmp.resolve("l"), a.toString().getBytes()); Files.write(tmp.resolve("r"), (a + "caf\u00e9 \u00a3\n").getBytes(StandardCharsets.ISO_8859_1));
        commander.view.DiffView v = new commander.view.DiffView(dir.child("l"), dir.child("r"));
        Ui.open(v);
        type("250\n");
        v.action("Goto");
        assertTrue(screen().contains("line 250") && !screen().contains("line 249"));
        press("home", "down", "down", "enter");                       // ISO-8859-1 is third
        v.action("SelectCodepage");
        type("300\n");
        v.action("Goto");
        assertTrue(screen().contains("caf\u00e9 \u00a3"), screen());
    }

    @Test void searchesInEveryCharset() throws Exception {
        Files.createDirectories(tmp.resolve("in"));
        Files.write(tmp.resolve("in/koi"), "\u041f\u0440\u0438\u0432\u0435\u0442".getBytes("KOI8-R")); Files.write(tmp.resolve("in/none"), "nothing".getBytes());
        var c = Find.class.getDeclaredConstructor(FileManager.class);
        c.setAccessible(true);
        var all = Find.class.getDeclaredField("allCharsets");
        all.setAccessible(true);
        var grep = Find.class.getDeclaredMethod("grep", VPath.class, Entry.class, java.util.regex.Pattern.class);
        grep.setAccessible(true);
        var hits = Find.class.getDeclaredField("hits");
        hits.setAccessible(true);
        for (boolean on : new boolean[]{false, true}) {
            Object f = c.newInstance((Object) null);
            all.set(null, on);
            for (String n : List.of("koi", "none")) { VPath p = dir.child("in").child(n); grep.invoke(f, p, p.stat(true), java.util.regex.Pattern.compile("\u0440\u0438\u0432")); }
            assertEquals(on ? 1 : 0, ((Collection<?>) hits.get(f)).size());
        }
        all.set(null, false);
    }

    @Test void menuKeysAreUnique() throws Exception {
        for (View v : List.of(new FileManager(dir, dir), edit("u.txt", ""))) for (Menu m : v.menus()) {
            Map<Character, String> seen = new HashMap<>();
            for (Menu.Item i : m.items) if (i != null) {
                int a = i.label().indexOf('&');
                if (a >= 0) { String o = seen.put(Character.toLowerCase(i.label().charAt(a + 1)), i.label()); assertNull(o, m.title + ": " + i.label()); }
            }
        }
    }

    @Test void menuBarTakesTitlesFirst() throws Exception {
        Ui.open(new FileManager(dir, dir));
        press("o", "esc");
        assertNull(Menu.run(Ui.active().menus(), 0, false));
        press("o", "c");
        assertEquals("OptConfig", Menu.run(Ui.active().menus(), 0, false));
    }

    @Test void copiesFifos() throws Exception {
        Assumptions.assumeFalse(Config.WINDOWS);
        assertEquals(0, new ProcessBuilder("mkfifo", tmp.resolve("pipe").toString()).start().waitFor());
        VPath d = VPath.local(Files.createDirectories(tmp.resolve("d")));
        FileJob j = new FileJob(FileJob.Kind.COPY, List.of(dir.child("pipe")));
        j.target(d, "*", true, "*");
        j.run();
        assertEquals(Entry.S_IFIFO, d.child("pipe").stat(false).mode & Entry.S_IFMT);
    }
}
