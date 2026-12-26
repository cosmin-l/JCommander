package commander.vfs;

import commander.Config;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Archives handled by external programs: either a helper script with the commands
 * list, copyout, copyin, rm, mkdir and rmdir, or the 7-Zip command line tool for rar, cab and friends.
 */
public final class ExternalFs extends TreeFs {
    private final String helper;
    private final boolean seven;
    private final String archive;
    private final File temp;

    private static final String SEVEN_EXT = "rar|cab|lha|lzh|chm|wim|msi|dmg|squashfs|vhd|vhdx|vmdk|hfs|xar|pkg|z01|ace";

    public static String sevenZip() {
        List<String> c = new ArrayList<>(List.of("7z", "7zz", "7za"));
        if (Config.WINDOWS) c.add(0, "C:\\Program Files\\7-Zip\\7z.exe");
        for (String s : c) { String p = which(s); if (p != null) return p; }
        return null;
    }

    public static String which(String cmd) {
        if (cmd.indexOf(File.separatorChar) >= 0) return Files.isExecutable(Path.of(cmd)) ? cmd : null;
        String path = System.getenv("PATH");
        if (path == null) return null;
        for (String d : path.split(File.pathSeparator)) for (String x : Config.WINDOWS ? new String[]{".exe", ".cmd", ".bat"} : new String[]{""}) {
            try { Path p = Path.of(d, cmd + x); if (Files.isExecutable(p) && !Files.isDirectory(p)) return p.toString(); } catch (InvalidPathException ignored) { }
        }
        return null;
    }

    /** Finds a program for this file name or returns null. Helper scripts are named after the extension they serve. */
    public static String helperFor(String name) {
        int d = name.lastIndexOf('.');
        if (d < 0) return null;
        String ext = name.substring(d + 1).toLowerCase();
        for (String x : Config.WINDOWS ? new String[]{".bat", ".cmd", ".exe"} : new String[]{""}) {
            Path p = Config.file("extfs.d").resolve(ext + x);
            if (Files.isExecutable(p)) return p.toString();
        }
        return ext.matches(SEVEN_EXT) ? sevenZip() : null;
    }

    public ExternalFs(VPath origin, String helper) throws IOException {
        super(origin, "uext");
        this.helper = helper;
        seven = Path.of(helper).getFileName().toString().toLowerCase().startsWith("7z");
        if (origin.isLocal()) { archive = origin.nio().toString(); temp = null; }
        else {
            String n = origin.name();
            temp = File.createTempFile("cmdr", n.substring(Math.max(0, n.lastIndexOf('.'))));
            temp.deleteOnExit();
            try (InputStream in = origin.read(); OutputStream o = new FileOutputStream(temp)) { in.transferTo(o); }
            archive = temp.getPath();
        }
        load();
    }

    private Process start(List<String> args) throws IOException {
        List<String> c = new ArrayList<>(List.of(helper));
        c.addAll(args);
        Process p = new ProcessBuilder(c).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        p.getOutputStream().close();
        return p;
    }

    private void run(String... args) throws IOException {
        Process p = start(List.of(args));
        p.getInputStream().transferTo(OutputStream.nullOutputStream());
        try { if (p.waitFor() != 0) throw new IOException(Path.of(helper).getFileName() + " failed with exit code " + p.exitValue()); }
        catch (InterruptedException e) { p.destroy(); throw new InterruptedIOException(); }
    }

    private void load() throws IOException {
        root = new Node(Entry.dir("/"));
        if (!seven) {
            Process p = start(List.of("list", archive));
            for (String l : new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).split("\r?\n")) {
                Entry e = LsParser.parse(l);
                if (e != null) { String n = e.name; add(n, e, () -> extract(n)); }
            }
            return;
        }
        Process p = start(List.of("l", "-slt", "-ba", "-p-", "-sccUTF-8", "--", archive));
        Map<String, String> m = new HashMap<>();
        for (String l : (new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8) + "\nPath = \n").split("\r?\n")) {
            int i = l.indexOf(" = ");
            if (l.startsWith("Path = ") && m.containsKey("Path")) { entry(m); m.clear(); }
            if (i > 0) m.put(l.substring(0, i), l.substring(i + 3));
        }
        try { if (p.waitFor() > 1) throw new IOException("7-Zip cannot open this archive"); } catch (InterruptedException e) { throw new InterruptedIOException(); }
    }

    private void entry(Map<String, String> m) {
        String path = m.get("Path");
        boolean dir = "+".equals(m.get("Folder")) || m.getOrDefault("Attributes", "").startsWith("D");
        Entry e = dir ? Entry.dir("") : new Entry("");
        try { e.size = Long.parseLong(m.getOrDefault("Size", "0")); } catch (NumberFormatException ignored) { }
        try { e.mtime = java.time.LocalDateTime.parse(m.getOrDefault("Modified", "").replaceFirst(" ", "T")).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(); } catch (java.time.DateTimeException ignored) { }
        add(path, e, () -> start(List.of("x", "-so", "-p-", "--", archive, path)).getInputStream());
    }

    private InputStream extract(String stored) throws IOException {
        File t = File.createTempFile("cmdr", null);
        t.deleteOnExit();
        run("copyout", archive, stored, t.getPath());
        return new FileInputStream(t) { @Override public void close() throws IOException { super.close(); t.delete(); } };
    }

    @Override protected void writable() throws IOException { if (seven || temp != null) super.writable(); }

    @Override public OutputStream write(String path, boolean append) throws IOException {
        OutputStream o = super.write(path, append);
        return new FilterOutputStream(o) {
            @Override public void write(byte[] b, int s, int n) throws IOException { out.write(b, s, n); }
            @Override public void close() throws IOException { super.close(); run("copyin", archive, path.substring(1), find(path).temp.getPath()); }
        };
    }
    @Override public void mkdir(String p) throws IOException { writable(); run("mkdir", archive, p.substring(1)); super.mkdir(p); }
    @Override public void delete(String p, boolean dir) throws IOException { writable(); run(dir ? "rmdir" : "rm", archive, p.substring(1)); super.delete(p, dir); }
    @Override public void rename(String a, String b) throws IOException { throw new LocalFs.CrossDevice(); }
    @Override public void setTimes(String p, long m, long a) { }
    @Override public void chmod(String p, int m) { }
    @Override public void symlink(String p, String t) throws IOException { throw unsupported("symbolic links"); }
}
