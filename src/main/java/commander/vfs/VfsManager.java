package commander.vfs;

import commander.Config;
import commander.tui.*;
import java.io.*;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

/** Creates and caches archive and remote file systems and resolves typed paths. */
public final class VfsManager {
    private VfsManager() {}
    private record Cached(Vfs fs, long mtime, long size) {}
    private static final Map<String, Cached> cache = new LinkedHashMap<>();
    private static final Pattern URL = Pattern.compile("^(ftp|ftps|sftp|ssh|sh|shell|fish)://(?:([^@/]*?)(?::([^@/]*))?@)?([^/:]+)(?::(\\d+))?(/.*)?$");
    private static final Pattern INNER = Pattern.compile("^(.*?)[/\\\\]u[a-z0-9]+://(.*)$");

    /** Sources that are not a file below a directory: undel://DEVICE, gitfs://REVISION@DIR, dpkg:// and rpms://, then !/path. */
    private static final Pattern SPECIAL = Pattern.compile("^(undel|gitfs|dpkg|rpms)://(.*?)(?:!(/.*)?)?$");

    public static boolean isArchive(String name) { return ArchiveFs.detect(name) != null || TextFs.detect(name) != null || ExternalFs.helperFor(name) != null; }

    private static synchronized VPath special(VPath cwd, String scheme, String src, String path) throws IOException {
        String key = scheme + "://" + src;
        VPath dev = null;
        String rev = "HEAD";
        if (scheme.equals("undel")) {
            if (src.isBlank()) throw new IOException("Name a partition or an image file, for example undel://sda1");
            VPath d = !src.contains("/") && !src.contains("\\") && !Config.WINDOWS && Files.exists(Path.of("/dev", src)) ? VPath.local("/dev/" + src) : resolve(cwd, src);
            if (!d.isLocal()) throw new IOException("The image must be a local file");
            dev = d;
            key = "undel://" + d;
        } else if (scheme.equals("gitfs")) {
            int a = src.indexOf('@');
            // "@{1}" and "@" are parts of a revision, a directory is absolute
            while (a >= 0 && !src.substring(a + 1).matches("(/|[A-Za-z]:|\\\\\\\\).*")) a = src.indexOf('@', a + 1);
            if (!(a < 0 ? src : src.substring(0, a)).isBlank()) rev = a < 0 ? src : src.substring(0, a);
            dev = a < 0 ? cwd : VPath.local(src.substring(a + 1));
            key = "gitfs://" + rev + "@" + dev;
        }
        Cached c = cache.get(key);
        if (c != null && scheme.equals("undel")) return new VPath(c.fs, norm(path));
        if (c != null && !path.equals("/")) return INNER.matcher(path).matches() ? within(new VPath(c.fs, "/"), path) : new VPath(c.fs, norm(path));
        if (c != null) { c.fs.close(); cache.remove(key); }               // the root is always read again
        Vfs fs = scheme.equals("undel") ? new UndelFs(dev) : new CommandFs(scheme, rev, dev);
        cache.put(key, new Cached(fs, 0, 0));
        return INNER.matcher(path).matches() ? within(new VPath(fs, "/"), path) : new VPath(fs, norm(path));
    }

    private static final Map<Vfs, Long> used = new WeakHashMap<>();

    /** Closes connections and archives that nobody looked at for some time. */
    public static synchronized void expire(Collection<Vfs> inUse, int seconds) {
        long now = System.currentTimeMillis();
        for (Vfs v : inUse) for (Vfs f = v; f != null; f = f.origin() == null ? null : f.origin().fs()) used.put(f, now);
        for (Cached c : cache.values()) used.putIfAbsent(c.fs, now);
        if (seconds <= 0) return;
        cache.values().removeIf(c -> {
            if (now - used.get(c.fs) < seconds * 1000L || c.fs instanceof TreeFs t && t.dirty) return false;
            c.fs.close();
            return true;
        });
    }

    /** Root directory of an archive file. */
    public static synchronized VPath enter(VPath file) throws IOException {
        Entry st = file.stat(true);
        String key = file.toString();
        Cached c = cache.get(key);
        if (c != null && c.mtime == st.mtime && c.size == st.size) return new VPath(c.fs, "/");
        if (c != null) { if (c.fs instanceof TreeFs t && t.dirty) return new VPath(c.fs, "/"); c.fs.close(); cache.remove(key); }
        ArchiveFs.Type t = ArchiveFs.detect(file.name());
        TextFs.Type x = TextFs.detect(file.name());
        Vfs fs;
        if (x != null) fs = new TextFs(file, x);
        else if (t != null) fs = new ArchiveFs(file, t);
        else {
            String h = ExternalFs.helperFor(file.name());
            if (h == null) throw new IOException("No handler for this archive type: " + file.name());
            fs = new ExternalFs(file, h);
        }
        cache.put(key, new Cached(fs, st.mtime, st.size));
        return new VPath(fs, "/");
    }

    /** Resolves user input relative to a directory: local paths, URLs and paths into archives. */
    public static VPath resolve(VPath cwd, String s) throws IOException { return resolve(cwd, s, false); }

    /** Like resolve, but an absolute path stays in the file system of cwd; for link targets and nested archives. */
    public static VPath within(VPath cwd, String s) throws IOException { return resolve(cwd, s, true); }

    private static VPath resolve(VPath cwd, String s, boolean inside) throws IOException {
        s = s.strip();
        if (s.length() > 1 && s.startsWith("\"") && s.endsWith("\"")) s = s.substring(1, s.length() - 1);
        Matcher m = SPECIAL.matcher(s);
        if (m.matches()) return special(cwd, m.group(1), m.group(2), m.group(3) == null ? "/" : m.group(3));
        m = INNER.matcher(s);
        if (m.matches() && !URL.matcher(s).matches() || m.matches() && m.group(1).contains("://")) {
            VPath in = enter(resolve(cwd, m.group(1), inside));
            String rest = m.group(2);
            Matcher n = INNER.matcher("/" + rest);
            if (n.matches()) return within(in, "/" + rest);
            return new VPath(in.fs(), norm("/" + rest));
        }
        m = URL.matcher(s);
        if (m.matches()) return remote(m);
        if (s.equals("~") || s.startsWith("~/") || s.startsWith("~\\")) return VPath.local(Path.of(System.getProperty("user.home"), s.substring(1)));
        if (s.isEmpty()) return cwd;
        if (!Config.WINDOWS && s.matches("~[a-z_][\\w.-]*(/.*)?")) {                        // ~user
            int i = s.indexOf('/');
            String u = s.substring(1, i < 0 ? s.length() : i);
            try { for (String l : Files.readAllLines(Path.of("/etc/passwd"))) { String[] f = l.split(":"); if (f.length > 5 && f[0].equals(u)) return local(f[5] + (i < 0 ? "" : s.substring(i))); } } catch (IOException ignored) { }
        }
        if (Config.WINDOWS) {
            if (s.matches("[A-Za-z]:")) return VPath.local(s + "\\");
            if (s.matches("[A-Za-z]:[/\\\\].*") || s.startsWith("\\\\")) return local(s);
            if (cwd.isLocal()) return s.startsWith("/") || s.startsWith("\\") ? local(cwd.nio().getRoot() + s.substring(1)) : local(cwd.nio() + "\\" + s);
            s = s.replace('\\', '/');
        }
        // on Unix an absolute path means the local disk, wherever the panel is; Windows paths have a drive letter
        if (s.startsWith("/")) return cwd.isLocal() || !inside && !Config.WINDOWS ? local(s) : new VPath(cwd.fs(), norm(s));
        if (cwd.isLocal()) return local(cwd.path() + "/" + s);
        VPath r = cwd;
        for (String p : s.split("/")) {
            if (p.isEmpty() || p.equals(".")) continue;
            if (p.equals("..")) { VPath u = r.parent(); if (u != null) r = u; } else r = r.child(p);
        }
        return r;
    }

    private static VPath local(String s) throws IOException {
        try { return VPath.local(s); } catch (InvalidPathException e) { throw new IOException("Invalid path: " + s); }
    }

    static String norm(String p) {
        Deque<String> d = new ArrayDeque<>();
        for (String s : p.split("/")) { if (s.isEmpty() || s.equals(".")) continue; if (s.equals("..")) d.pollLast(); else d.addLast(s); }
        return "/" + String.join("/", d);
    }

    private static synchronized VPath remote(Matcher m) throws IOException {
        String scheme = m.group(1), user = dec(m.group(2)), pass = dec(m.group(3)), host = m.group(4), path = m.group(6);
        int port = m.group(5) == null ? 0 : Integer.parseInt(m.group(5));
        boolean ftp = scheme.startsWith("ftp"), shell = !ftp && !scheme.equals("sftp");
        if (ftp && (user == null || user.isEmpty())) {
            String[] rc = Config.flag("ftp_netrc", true) ? netrc(host) : null;
            user = rc != null ? rc[0] : "anonymous";
            if (pass == null) pass = rc != null ? rc[1] : Config.str("ftp_anonymous_password", "anonymous@");
        }
        String url = (shell ? "sh" : scheme) + "://" + (user == null || user.equals("anonymous") ? "" : user + "@") + host + (port > 0 ? ":" + port : "");
        Cached c = cache.get(url);
        Vfs fs;
        if (c != null) fs = c.fs;
        else {
            if (ftp && pass == null) { String u = user; pass = Ui.call(() -> Msg.password("FTP", "Password for " + u + "@" + host)); if (pass == null) throw new IOException("Cancelled"); }
            fs = ftp ? new FtpFs(url, host, port > 0 ? port : 21, user, pass, scheme.equals("ftps")) : new SshFs(url, host, port, user, pass, shell);
            cache.put(url, new Cached(fs, 0, 0));
        }
        used.put(fs, System.currentTimeMillis());
        String home = fs instanceof FtpFs f ? f.home : ((SshFs) fs).home;
        if (path == null || path.equals("/~")) path = home;
        else if (path.startsWith("/~/")) path = home + path.substring(2);
        return new VPath(fs, norm(path));
    }

    private static String dec(String s) { return s == null ? null : URLDecoder.decode(s.replace("+", "%2B"), StandardCharsets.UTF_8); }

    private static String[] netrc(String host) {
        try {
            String[] t = Files.readString(Path.of(System.getProperty("user.home"), ".netrc")).split("\\s+");
            for (int i = 0; i + 1 < t.length; i++) if (t[i].equals("machine") && t[i + 1].equals(host)) {
                String u = null, p = "";
                for (int j = i + 2; j + 1 < t.length && !t[j].equals("machine"); j += 2) { if (t[j].equals("login")) u = t[j + 1]; if (t[j].equals("password")) p = t[j + 1]; }
                return u == null ? null : new String[]{u, p};
            }
        } catch (IOException ignored) { }
        return null;
    }

    public static synchronized List<String> active() { return new ArrayList<>(cache.keySet()); }
    public static synchronized Vfs byName(String n) { Cached c = cache.get(n); return c == null ? null : c.fs; }
    public static synchronized void free(String n) { Cached c = cache.remove(n); if (c != null) c.fs.close(); }

    /** The archive was rewritten: remember its new time stamp so that it stays open. */
    public static synchronized void refreshed(Vfs fs) {
        for (Map.Entry<String, Cached> e : cache.entrySet()) if (e.getValue().fs == fs && fs.origin() != null) {
            try { Entry st = fs.origin().stat(true); e.setValue(new Cached(fs, st.mtime, st.size)); } catch (IOException ignored) { }
        }
    }

    public static void flush(Vfs fs) throws IOException { fs.flush(); refreshed(fs); }

    /** A local file with the same content; remote files are downloaded to a private temporary directory. */
    public static Path localCopy(VPath p) throws IOException {
        if (p.isLocal()) return p.nio();
        Path d = Files.createTempDirectory("cmdr");
        d.toFile().deleteOnExit();
        Path t = d.resolve(p.name().replaceAll("[\\\\/:*?\"<>|]", "_"));
        t.toFile().deleteOnExit();
        try (InputStream in = p.read()) { Files.copy(in, t); }
        return t;
    }

    public static synchronized void closeAll() { for (Cached c : cache.values()) c.fs.close(); cache.clear(); }
}
