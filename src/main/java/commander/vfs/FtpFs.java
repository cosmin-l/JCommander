package commander.vfs;

import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;
import org.apache.commons.net.ftp.*;

/** FTP and FTPS. Every open stream owns its control connection, idle connections are pooled. */
public final class FtpFs extends Vfs {
    private final String url, host, user, pass;
    private final int port;
    private final boolean tls;
    private final Deque<FTPClient> idle = new ArrayDeque<>();
    private final Map<String, List<Entry>> cache = new HashMap<>();
    public String home = "/";

    public FtpFs(String url, String host, int port, String user, String pass, boolean tls) throws IOException {
        this.url = url; this.host = host; this.port = port; this.user = user; this.pass = pass; this.tls = tls;
        FTPClient c = take();
        String d = c.printWorkingDirectory();
        if (d != null && d.startsWith("/")) home = d;
        give(c);
    }

    /** Protocol log requested on the command line; passwords are masked. */
    public static PrintWriter log;
    private java.nio.charset.Charset names = standardNames();
    private final Map<String, Long> read = new HashMap<>();

    private static java.nio.charset.Charset standardNames() {
        try { return java.nio.charset.Charset.forName(commander.Config.str("ftp_encoding", "UTF-8")); } catch (IllegalArgumentException e) { return java.nio.charset.StandardCharsets.UTF_8; }
    }

    @Override public java.nio.charset.Charset names() { return names; }
    @Override public void names(java.nio.charset.Charset c) { names = c; close(); synchronized (cache) { cache.clear(); } }

    private FTPClient take() throws IOException {
        synchronized (idle) {
            while (!idle.isEmpty()) {
                FTPClient c = idle.pop();
                try { if (c.sendNoOp()) return c; } catch (IOException e) { drop(c); }
            }
        }
        FTPClient c = tls ? new FTPSClient(false) : new FTPClient();
        c.setConnectTimeout(20000);
        c.setControlEncoding(names.name());
        if (log != null) c.addProtocolCommandListener(new org.apache.commons.net.PrintCommandListener(log, true));
        // a proxy of the usual gateway kind expects the real host as a part of the user name
        String proxy = commander.Config.flag("ftp_use_proxy", false) ? commander.Config.str("ftp_proxy", "").strip() : "";
        String login = user;
        if (!proxy.isEmpty() && !List.of(commander.Config.str("ftp_no_proxy", "localhost 127.0.0.1").split("[\\s,;]+")).contains(host)) {
            int i = proxy.lastIndexOf(':');
            login = user + "@" + host + (port == 21 ? "" : ":" + port);
            try { c.connect(i < 0 ? proxy : proxy.substring(0, i), i < 0 ? 21 : Integer.parseInt(proxy.substring(i + 1))); } catch (NumberFormatException e) { throw new IOException("Invalid FTP proxy: " + proxy); }
        } else c.connect(host, port);
        if (!FTPReply.isPositiveCompletion(c.getReplyCode())) { drop(c); throw new IOException(host + ": connection refused by server"); }
        c.setSoTimeout(60000);
        if (!c.login(login, pass)) { String r = c.getReplyString(); drop(c); throw new IOException("Login failed: " + r.trim()); }
        if (c instanceof FTPSClient s) { s.execPBSZ(0); s.execPROT("P"); }
        if (commander.Config.flag("ftp_passive", true)) c.enterLocalPassiveMode();
        c.setFileType(FTP.BINARY_FILE_TYPE);
        c.setListHiddenFiles(true);
        return c;
    }

    private void give(FTPClient c) { synchronized (idle) { idle.push(c); } }
    private static void drop(FTPClient c) { try { c.disconnect(); } catch (IOException ignored) { } }

    private interface Op<T> { T run(FTPClient c) throws IOException; }

    private <T> T with(Op<T> op) throws IOException {
        FTPClient c = take();
        boolean ok = false;
        try { T r = op.run(c); ok = true; return r; }
        catch (Refused e) { ok = true; throw e; }
        finally { if (ok) give(c); else drop(c); }
    }

    private static final class Refused extends IOException { Refused(FTPClient c) { super(c.getReplyString() == null ? "FTP error" : c.getReplyString().trim()); } }
    private static void check(FTPClient c, boolean ok) throws IOException { if (!ok) throw new Refused(c); }

    private void changed(String path) { synchronized (cache) { cache.remove(parentOf(path)); cache.remove(path); } }

    @Override public String display(String p) { return url + p; }

    @Override public List<Entry> list(String path) throws IOException {
        List<Entry> r = with(c -> {
            check(c, c.changeWorkingDirectory(path));
            FTPFile[] fs = c.listFiles();
            c.changeWorkingDirectory("/");                    // a directory in use cannot be removed
            List<Entry> l = new ArrayList<>();
            for (FTPFile f : fs) {
                if (f == null || f.getName() == null) continue;
                String n = f.getName();
                if (n.equals(".") || n.equals("..") || n.isEmpty()) continue;
                Entry e = new Entry(n);
                int perm = 0;
                for (int a = 0; a < 3; a++) for (int p = 0; p < 3; p++) if (f.hasPermission(a, p)) perm |= 1 << (8 - a * 3 - p);
                e.mode = f.isDirectory() ? Entry.S_IFDIR | (perm == 0 ? 0755 : perm) : f.isSymbolicLink() ? Entry.S_IFLNK | 0777 : Entry.S_IFREG | (perm == 0 ? 0644 : perm);
                e.link = f.getLink();
                e.size = Math.max(0, f.getSize());
                if (f.getTimestamp() != null) e.mtime = e.atime = e.ctime = f.getTimestamp().getTimeInMillis();
                e.owner = Objects.toString(f.getUser(), ""); e.group = Objects.toString(f.getGroup(), "");
                if (e.isLink()) { e.linkToDir = c.changeWorkingDirectory(child(path, n)); if (e.linkToDir) c.changeWorkingDirectory("/"); }
                l.add(e);
            }
            return l;
        });
        synchronized (cache) { cache.put(path, r); read.put(path, System.currentTimeMillis()); }
        return new ArrayList<>(r);
    }

    @Override public Entry stat(String path, boolean follow) throws IOException {
        if (path.equals("/")) return Entry.dir("/");
        String dir = parentOf(path), name = path.substring(path.lastIndexOf('/') + 1);
        List<Entry> l;
        synchronized (cache) { l = cache.get(dir); if (l != null && System.currentTimeMillis() - read.getOrDefault(dir, 0L) > commander.Config.num("ftp_cache_seconds", 900) * 1000L) l = null; }
        if (l == null) l = list(dir);
        for (Entry e : l) if (e.name.equals(name)) return e;
        throw new FileNotFoundException(display(path));
    }

    @Override public InputStream read(String path, long offset) throws IOException {
        FTPClient c = take();
        c.setRestartOffset(offset);
        InputStream in = c.retrieveFileStream(path);
        if (in == null) { IOException e = new Refused(c); give(c); throw e; }
        return new FilterInputStream(in) {
            boolean done, eof;
            @Override public int read() throws IOException { int r = super.read(); if (r < 0) eof = true; return r; }
            @Override public int read(byte[] b, int o, int n) throws IOException { int r = super.read(b, o, n); if (r < 0) eof = true; return r; }
            @Override public void close() throws IOException {
                if (done) return;
                done = true;
                super.close();
                if (eof && c.completePendingCommand()) give(c); else drop(c);
            }
        };
    }

    @Override public OutputStream write(String path, boolean append) throws IOException {
        FTPClient c = take();
        OutputStream out = append ? c.appendFileStream(path) : c.storeFileStream(path);
        if (out == null) { IOException e = new Refused(c); give(c); throw e; }
        changed(path);
        return new BufferedOutputStream(out, 65536) {
            boolean done;
            @Override public void close() throws IOException {
                if (done) return;
                done = true;
                try { super.close(); } catch (IOException e) { drop(c); throw e; }
                if (!c.completePendingCommand()) { IOException e = new Refused(c); drop(c); throw e; }
                give(c);
            }
        };
    }

    private void cmd(String path, Op<Boolean> op) throws IOException { with(c -> { check(c, op.run(c)); return null; }); changed(path); }

    @Override public void mkdir(String p) throws IOException { cmd(p, c -> c.makeDirectory(p)); }
    @Override public void delete(String p, boolean dir) throws IOException { cmd(p, c -> dir ? c.removeDirectory(p) : c.deleteFile(p)); }
    @Override public void rename(String a, String b) throws IOException { cmd(a, c -> c.rename(a, b)); changed(b); }
    @Override public void chmod(String p, int mode) throws IOException { cmd(p, c -> c.sendSiteCommand("CHMOD " + Integer.toOctalString(mode & 07777) + " " + p)); }

    @Override public void setTimes(String p, long mtime, long atime) throws IOException {
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMddHHmmss");
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        with(c -> c.setModificationTime(p, f.format(new Date(mtime))));   // MFMT is optional, a refusal is not an error
        changed(p);
    }

    @Override public void close() {
        synchronized (idle) { for (FTPClient c : idle) { try { c.logout(); } catch (IOException ignored) { } drop(c); } idle.clear(); }
    }
}
