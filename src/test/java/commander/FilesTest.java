package commander;

import static org.junit.jupiter.api.Assertions.*;

import commander.app.*;
import commander.edit.Editor;
import commander.tui.*;
import commander.vfs.*;
import java.nio.file.*;
import java.util.*;
import org.apache.ftpserver.*;
import org.apache.ftpserver.ftplet.*;
import org.apache.ftpserver.listener.ListenerFactory;
import org.apache.ftpserver.usermanager.impl.*;
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;
import org.apache.sshd.server.shell.ProcessShellCommandFactory;
import org.apache.sshd.sftp.server.SftpSubsystemFactory;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class FilesTest extends TestBase {
    @TempDir Path tmp;
    VPath src, dst;

    @BeforeEach void tree() throws Exception {
        src = VPath.local(Files.createDirectories(tmp.resolve("src")));
        dst = VPath.local(Files.createDirectories(tmp.resolve("dst")));
        put(src.child("a.txt"), "alpha"); put(src.child("ü 日.txt"), "unicode");
        src.child("d").fs().mkdir(src.child("d").path());
        put(src.child("d").child("deep.txt"), "deep");
    }
    @AfterEach void done() { VfsManager.closeAll(); }

    private static void job(FileJob.Kind k, List<VPath> s, VPath to, String mask) throws Exception { FileJob j = new FileJob(k, s); if (to != null) j.target(to, "*", true, mask); j.run(); Ui.pollKey(1); }
    private List<VPath> all(VPath d) throws Exception { List<VPath> r = new ArrayList<>(); for (Entry e : d.list()) r.add(d.child(e.name)); return r; }
    private static Set<String> names(VPath d) throws Exception { Set<String> r = new TreeSet<>(); for (Entry e : d.list()) r.add(e.name); return r; }

    /** Copies a tree there and back, then renames, appends and deletes on the file system under test. */
    private void exercise(VPath base) throws Exception {
        job(FileJob.Kind.COPY, all(src), base, "*");
        assertEquals("alpha", get(base.child("a.txt")));
        assertEquals("unicode", get(base.child("ü 日.txt")));
        assertEquals("deep", get(base.child("d").child("deep.txt")));
        assertTrue(base.child("d").stat(false).isDir());
        assertEquals(5, base.child("a.txt").stat(true).size);
        job(FileJob.Kind.MOVE, List.of(base.child("a.txt")), base, "b.txt");
        assertFalse(base.child("a.txt").exists());
        assertEquals("alpha", get(base.child("b.txt")));
        VPath back = dst.child("back" + System.nanoTime());
        back.fs().mkdir(back.path());
        job(FileJob.Kind.MOVE, all(base), back, "*");
        assertEquals(Set.of("b.txt", "d", "ü 日.txt"), names(back));
        assertEquals("deep", get(back.child("d").child("deep.txt")));
        assertTrue(names(base).isEmpty(), () -> { try { return names(base).toString(); } catch (Exception e) { return "" + e; } });
    }

    @Test void local() throws Exception { VPath l = dst.child("l"); l.fs().mkdir(l.path()); exercise(l); }

    @Test void archives() throws Exception {
        for (String n : List.of("t.zip", "t.tar", "t.tar.gz", "t.tar.xz", "t.tar.bz2", "t.tar.zst", "t.7z", "t.cpio")) {
            VPath f = dst.child(n);
            // an empty file is a new archive
            put(f, "");
            VPath in;
            in = VfsManager.enter(f);
            job(FileJob.Kind.COPY, all(src), in, "*");
            VfsManager.closeAll();
            in = VfsManager.enter(f);
            assertEquals("deep", get(in.child("d").child("deep.txt")), n);
            assertEquals("unicode", get(in.child("ü 日.txt")), n);
            job(FileJob.Kind.DELETE, List.of(in.child("a.txt")), null, null);
            VfsManager.closeAll();
            in = VfsManager.resolve(dst, f + "/uany://d");
            assertEquals(Set.of("deep.txt"), names(in), n);
            assertFalse(in.parent().child("a.txt").exists(), n);
            assertTrue(in.parent().parent().same(dst), n);
        }
    }

    private static void seed(VPath f) throws Exception {
        if (f.name().endsWith("7z")) try (var z = new org.apache.commons.compress.archivers.sevenz.SevenZOutputFile(f.file())) { var e = new org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry(); e.setName("seed"); z.putArchiveEntry(e); z.write(new byte[]{1}); z.closeArchiveEntry(); }
        else try (var z = new java.util.zip.ZipOutputStream(f.write())) { z.putNextEntry(new java.util.zip.ZipEntry("seed")); z.write(1); }
    }

    /** The other panel offers its absolute path as the target; that must not end up inside the archive. */
    @Test void absolutePathsLeaveTheArchive() throws Exception {
        try (var z = new java.util.zip.ZipOutputStream(Files.newOutputStream(tmp.resolve("o.zip")))) { z.putNextEntry(new java.util.zip.ZipEntry("in.txt")); z.write('x'); }
        VPath z = VfsManager.enter(VPath.local(tmp).child("o.zip"));
        assertEquals(dst, VfsManager.resolve(z, dst.toString()));
        FileManager m = new FileManager(z, dst);
        Ui.open(m);
        m.handle(Key.of("down"));
        press("enter");
        m.action("Copy");
        for (int i = 0; i < 100 && !FileJob.jobs.isEmpty(); i++) Thread.sleep(20);
        assertEquals("x", get(dst.child("in.txt")));
    }

    @Test void nestedArchive() throws Exception {
        VPath z = src.child("in.zip"), o = dst.child("out.tar.gz");
        seed(z); put(o, "");
        job(FileJob.Kind.COPY, List.of(z), VfsManager.enter(o), "*");
        VPath deep = VfsManager.resolve(dst, "out.tar.gz/utar://in.zip/uzip://");
        assertEquals(Set.of("seed"), names(deep));
        job(FileJob.Kind.COPY, List.of(src.child("a.txt")), deep, "*");
        VfsManager.closeAll();
        assertEquals("alpha", get(VfsManager.resolve(dst, "out.tar.gz/utar://in.zip/uzip://a.txt")));
    }

    @Test void conflictAnswers() throws Exception {
        put(dst.child("a.txt"), "old");
        press("alt-n");
        job(FileJob.Kind.COPY, List.of(src.child("a.txt")), dst, "*");
        assertEquals("old", get(dst.child("a.txt")));
        press("alt-p");
        job(FileJob.Kind.COPY, List.of(src.child("a.txt")), dst, "*");
        assertEquals("oldalpha", get(dst.child("a.txt")));
        press("alt-n");
        job(FileJob.Kind.MOVE, List.of(src.child("a.txt")), dst, "*");
        assertEquals("alpha", get(src.child("a.txt")), "a refused move keeps the source");
        press("alt-y");
        job(FileJob.Kind.MOVE, List.of(src.child("a.txt")), dst, "*");
        assertEquals("alpha", get(dst.child("a.txt")));
        assertFalse(src.child("a.txt").exists());
    }

    @Test void refusesDangerousTargets() throws Exception {
        press("alt-a");
        job(FileJob.Kind.COPY, List.of(src.child("a.txt")), src, "*");
        assertEquals("alpha", get(src.child("a.txt")));
        press("alt-a");
        job(FileJob.Kind.MOVE, List.of(src.child("d")), src.child("d"), "*");
        assertEquals("deep", get(src.child("d").child("deep.txt")));
        press("alt-n");
        job(FileJob.Kind.DELETE, List.of(src.child("d")), null, null);
        assertTrue(src.child("d").child("deep.txt").exists());
        press("alt-y");
        job(FileJob.Kind.DELETE, List.of(src.child("d")), null, null);
        assertFalse(src.child("d").exists());
    }

    /** Moving between file systems must not lose files that were refused. */
    @Test void refusedMoveIntoArchiveKeepsSource() throws Exception {
        VPath z = dst.child("m.zip");
        seed(z);
        VPath in = VfsManager.enter(z);
        job(FileJob.Kind.COPY, List.of(src.child("a.txt")), in, "*");
        put(src.child("a.txt"), "newer");
        in = VfsManager.enter(z);
        press("alt-n");
        job(FileJob.Kind.MOVE, List.of(src.child("a.txt")), in, "*");
        assertEquals("newer", get(src.child("a.txt")));
        assertEquals("alpha", get(VfsManager.enter(z).child("a.txt")));
    }

    @Test void deletingLinkKeepsTarget() throws Exception {
        Path l = tmp.resolve("lnk");
        try { Files.createSymbolicLink(l, src.child("d").nio()); } catch (Exception e) { Assumptions.abort("no symlink rights"); }
        job(FileJob.Kind.DELETE, List.of(VPath.local(l)), null, null);
        assertFalse(Files.exists(l, LinkOption.NOFOLLOW_LINKS));
        assertTrue(src.child("d").child("deep.txt").exists());
    }

    @Test void sftpAndShell() throws Exception {
        try (SshServer s = SshServer.setUpDefaultServer()) {
            s.setPort(0); s.setHost("127.0.0.1");
            s.setKeyPairProvider(new SimpleGeneratorHostKeyProvider(tmp.resolve("hostkey")));
            s.setPasswordAuthenticator((u, p, x) -> u.equals("joe") && p.equals("secret"));
            s.setSubsystemFactories(List.of(new SftpSubsystemFactory()));
            Path remote = Files.createDirectories(tmp.resolve("remote"));
            s.setFileSystemFactory(new VirtualFileSystemFactory(remote));
            s.setCommandFactory((c, cmd) -> new org.apache.sshd.server.shell.ProcessShellFactory(cmd, "/bin/sh", "-c", cmd).createShell(c));
            s.start();
            press("alt-y");                                   // accept the host key
            VPath r = VfsManager.resolve(src, "sftp://joe:secret@127.0.0.1:" + s.getPort() + "/");
            assertFalse(r.toString().contains("secret"), "the password is never displayed");
            exercise(r);
            if (!Config.WINDOWS) {
                Path w = Files.createDirectories(tmp.resolve("shell dir"));
                VfsManager.closeAll();
                exercise(VfsManager.resolve(src, "sh://joe:secret@127.0.0.1:" + s.getPort() + w));
            }
            VfsManager.closeAll();
            s.stop(true);
        }
    }

    @Test void ftp() throws Exception {
        FtpServerFactory f = new FtpServerFactory();
        ListenerFactory lf = new ListenerFactory();
        lf.setPort(0); lf.setServerAddress("127.0.0.1");
        var l = lf.createListener();
        f.addListener("default", l);
        BaseUser u = new BaseUser();
        u.setName("joe"); u.setPassword("secret"); u.setHomeDirectory(Files.createDirectories(tmp.resolve("ftp")).toString());
        u.setAuthorities(List.<Authority>of(new WritePermission()));
        f.getUserManager().save(u);
        FtpServer s = f.createServer();
        s.start();
        java.io.StringWriter log = new java.io.StringWriter();
        FtpFs.log = new java.io.PrintWriter(log, true);
        try {
            exercise(VfsManager.resolve(src, "ftp://joe:secret@127.0.0.1:" + l.getPort() + "/"));
            assertTrue(log.toString().contains("USER") && !log.toString().contains("secret"), "the log has no passwords");
            // the gateway gets the real host as a part of the user name
            u.setName("joe@files.invalid"); u.setPassword("secret");
            f.getUserManager().save(u);
            Config.set("ftp_use_proxy", "true"); Config.set("ftp_proxy", "127.0.0.1:" + l.getPort());
            VPath r = VfsManager.resolve(src, "ftp://joe:secret@files.invalid/");
            put(r.child("via"), "proxy");
            assertEquals("proxy", get(r.child("via")));
        } finally { Config.ini.sections.clear(); FtpFs.log = null; VfsManager.closeAll(); s.stop(); }
    }

    @Test void editorSavesLosslessly() throws Exception {
        VPath f = src.child("e.txt");
        byte[] raw = {'a', '\r', '\n', (byte) 0xff, 'b', '\r', '\n'};
        Files.write(f.nio(), raw);
        Editor e = Editor.open(f, 0);
        e.handle(Key.chr('X'));
        e.action("Save");
        assertArrayEquals(new byte[]{'X', 'a', '\r', '\n', (byte) 0xff, 'b', '\r', '\n'}, Files.readAllBytes(f.nio()));
        e.action("Undo");
        e.action("Save");
        assertArrayEquals(raw, Files.readAllBytes(f.nio()));
        e.action("Quit");
        assertTrue(Ui.views.isEmpty());
        assertEquals(Set.of("a.txt", "d", "e.txt", "ü 日.txt"), names(src), "no lock files are left");
    }

    @Test void editorReplaceAndBlocks() throws Exception {
        VPath f = src.child("r.txt");
        put(f, "one two\ntwo one\nend");
        Editor e = Editor.open(f, 0);
        type("two"); press("tab"); type("2"); press("tab", "down"); type(" "); press("enter", "alt-l", "enter");
        e.action("Replace");
        assertEquals("one 2\n2 one\nend", e.buffer().all());
        e.action("Undo"); e.action("Undo");
        for (String k : List.of("ctrl-home", "f3", "down", "f3", "ctrl-end", "f6")) e.handle(Key.of(k));
        assertTrue(e.buffer().all().startsWith("two one\nendone two") || e.buffer().all().startsWith("2 one\nendone 2"), e.buffer().all());
    }

    @Test void panelsNavigate() throws Exception {
        FileManager m = new FileManager(src, dst);
        Ui.open(m);
        assertEquals("..", m.active().cur().name);
        m.handle(Key.of("down"));
        assertEquals("d", m.active().cur().name);
        m.handle(Key.of("enter"));
        assertEquals("d", m.active().dir.name());
        m.handle(Key.of("enter"));
        assertEquals("d", m.active().cur().name, "going up keeps the cursor on the old directory");
        for (String a : List.of("SplitToggle", "Info", "QuickView", "Tree", "Tree", "CycleListing", "CycleListing", "CycleListing", "Swap", "ShowHidden", "ShowHidden", "SplitToggle")) { m.action(a); assertFalse(screen().isBlank(), a); }
        type("*.txt\n");
        m.active().cd(src);
        m.action("Select");
        assertEquals(2, m.active().selection(false).size());
        press("enter");
        m.action("Copy");
        for (int i = 0; i < 100 && !FileJob.jobs.isEmpty(); i++) Thread.sleep(20);
        assertEquals(Set.of("a.txt", "ü 日.txt"), names(dst));
    }
}
