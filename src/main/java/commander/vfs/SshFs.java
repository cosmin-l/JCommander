package commander.vfs;

import com.jcraft.jsch.*;
import commander.tui.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** SFTP access, or plain shell commands over SSH for hosts without an SFTP server. */
public final class SshFs extends Vfs {
    private final String url;
    private final Session session;
    private final boolean shell;
    private final Deque<ChannelSftp> idle = new ArrayDeque<>();
    public String home = "/";

    public SshFs(String url, String host, int port, String user, String password, boolean shell) throws IOException {
        this.url = url; this.shell = shell;
        try {
            JSch js = new JSch();
            Path ssh = Path.of(System.getProperty("user.home"), ".ssh");
            Path known = ssh.resolve("known_hosts");
            if (!Files.exists(known)) { Files.createDirectories(ssh); Files.createFile(known); }
            js.setKnownHosts(known.toString());
            if (Files.exists(ssh.resolve("config"))) {
                ConfigRepository.Config cfg = OpenSSHConfig.parseFile(ssh.resolve("config").toString()).getConfig(host);
                if (cfg.getHostname() != null) host = cfg.getHostname();
                if (user == null && cfg.getUser() != null) user = cfg.getUser();
                if (port <= 0 && cfg.getPort() > 0) port = cfg.getPort();
                String id = cfg.getValue("IdentityFile");
                if (id != null) addKey(js, Path.of(id.replaceFirst("^~", java.util.regex.Matcher.quoteReplacement(System.getProperty("user.home")))));
            }
            for (String k : new String[]{"id_ed25519", "id_ecdsa", "id_rsa"}) addKey(js, ssh.resolve(k));
            session = js.getSession(user == null ? System.getProperty("user.name") : user, host, port <= 0 ? 22 : port);
            if (password != null) session.setPassword(password);
            session.setUserInfo(new Ask(password));
            session.setConfig("StrictHostKeyChecking", "ask");
            session.setConfig("PreferredAuthentications", "publickey,keyboard-interactive,password");
            session.setServerAliveInterval(30000);
            session.connect(20000);
            if (shell) home = exec("pwd", null).trim();
            else { ChannelSftp c = take(); home = c.getHome(); give(c); }
        } catch (JSchException | SftpException e) { throw new IOException("SSH: " + e.getMessage(), e); }
    }

    private static void addKey(JSch js, Path p) { try { if (Files.isReadable(p)) js.addIdentity(p.toString()); } catch (JSchException ignored) { } }

    /** Asks for passwords and host key confirmation in dialogs. */
    private static final class Ask implements UserInfo, UIKeyboardInteractive {
        private String given, last;
        private boolean used;
        Ask(String p) { given = p; }
        private boolean ask(String msg) {
            if (given != null && !used) { used = true; last = given; return true; }
            last = Ui.call(() -> Msg.password("SSH", msg));
            return last != null;
        }
        @Override public String getPassphrase() { return last; }
        @Override public String getPassword() { return last; }
        @Override public boolean promptPassword(String m) { return ask(m); }
        @Override public boolean promptPassphrase(String m) { last = Ui.call(() -> Msg.password("SSH key", m)); return last != null; }
        @Override public boolean promptYesNo(String m) { return Ui.call(() -> Msg.query("SSH", m, true, "&Yes", "&No") == 0); }
        @Override public void showMessage(String m) { Ui.call(() -> { Msg.info("SSH", m); return null; }); }
        @Override public String[] promptKeyboardInteractive(String dest, String name, String ins, String[] prompt, boolean[] echo) {
            String[] r = new String[prompt.length];
            for (int i = 0; i < r.length; i++) { if (!ask(dest + " " + prompt[i])) return null; r[i] = last; }
            return r;
        }
    }

    private ChannelSftp take() throws IOException {
        synchronized (idle) { while (!idle.isEmpty()) { ChannelSftp c = idle.pop(); if (c.isConnected()) return c; } }
        try { ChannelSftp c = (ChannelSftp) session.openChannel("sftp"); c.connect(20000); return c; }
        catch (JSchException e) { throw new IOException("SFTP: " + e.getMessage(), e); }
    }

    private void give(ChannelSftp c) { synchronized (idle) { idle.push(c); } }

    private interface Op<T> { T run(ChannelSftp c) throws SftpException, IOException; }

    private <T> T sftp(String path, Op<T> op) throws IOException {
        ChannelSftp c = take();
        try { return op.run(c); }
        catch (SftpException e) { throw map(path, e); }
        finally { give(c); }
    }

    private IOException map(String path, SftpException e) {
        return e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE ? new FileNotFoundException(display(path)) : new IOException(display(path) + ": " + e.getMessage(), e);
    }

    // ---- shell mode ----

    private static String q(String s) { return "'" + s.replace("'", "'\\''") + "'"; }

    private String exec(String cmd, InputStream stdin) throws IOException {
        try {
            ChannelExec ch = (ChannelExec) session.openChannel("exec");
            ch.setCommand("LC_ALL=C; export LC_ALL; " + cmd);
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            ch.setErrStream(err);
            ch.setInputStream(stdin);
            InputStream in = ch.getInputStream();
            ch.connect(20000);
            byte[] out = in.readAllBytes();
            waitFor(ch);
            ch.disconnect();
            if (ch.getExitStatus() != 0) {
                String m = err.toString(StandardCharsets.UTF_8).trim();
                if (m.contains("No such file")) throw new FileNotFoundException(m);
                throw new IOException(m.isEmpty() ? "Remote command failed: " + cmd : m);
            }
            return new String(out, StandardCharsets.UTF_8);
        } catch (JSchException e) { throw new IOException("SSH: " + e.getMessage(), e); }
    }

    private static void waitFor(Channel ch) {
        for (int i = 0; i < 1000 && !ch.isClosed(); i++) try { Thread.sleep(10); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
    }

    private List<Entry> ls(String args) throws IOException {
        List<Entry> r = new ArrayList<>();
        String out;
        try { out = exec("ls -la --full-time " + args, null); }
        catch (FileNotFoundException e) { throw e; }
        catch (IOException e) { out = exec("ls -la " + args, null); }
        for (String l : out.split("\n")) { Entry e = LsParser.parse(l.replaceFirst("(\\.\\d+)? ([-+]\\d{4}) ", " $2 ")); if (e != null) r.add(e); }
        return r;
    }

    @Override public String display(String p) { return url + p; }

    @Override public List<Entry> list(String path) throws IOException {
        List<Entry> r = new ArrayList<>();
        if (shell) r = ls("-- " + q(path + "/"));
        else for (Object o : sftp(path, c -> c.ls(esc(path)))) { ChannelSftp.LsEntry l = (ChannelSftp.LsEntry) o; r.add(conv(l.getFilename(), l.getAttrs(), l.getLongname())); }
        r.removeIf(e -> e.name.equals(".") || e.name.equals(".."));
        Set<String> dirs = null;
        for (Entry e : r) if (e.isLink()) {
            if (shell) {
                if (dirs == null) dirs = new HashSet<>(List.of(exec("cd " + q(path) + " && for f in * .*; do if [ -d \"$f\" ]; then printf '%s\\n' \"$f\"; fi; done; true", null).split("\n")));
                e.linkToDir = dirs.contains(e.name);
            } else try {
                e.link = sftp(path, c -> c.readlink(esc(child(path, e.name))));
                e.linkToDir = sftp(path, c -> c.stat(esc(child(path, e.name)))).isDir();
            } catch (IOException x) { e.broken = true; }
        }
        return r;
    }

    private static Entry conv(String name, SftpATTRS a, String longName) {
        Entry e = new Entry(name);
        e.mode = a.getPermissions(); e.size = a.getSize();
        e.mtime = a.getMTime() * 1000L; e.atime = a.getATime() * 1000L; e.ctime = e.mtime;
        e.uid = a.getUId(); e.gid = a.getGId();
        e.owner = "" + e.uid; e.group = "" + e.gid;
        if (longName != null) { String[] p = longName.split("\\s+"); if (p.length > 4) { e.owner = p[2]; e.group = p[3]; } }
        return e;
    }

    /** JSch treats some characters in paths as patterns. */
    private static String esc(String p) { return p.replaceAll("([\\\\*?\\[\\]{}])", "\\\\$1"); }

    @Override public Entry stat(String path, boolean follow) throws IOException {
        String name = path.substring(path.lastIndexOf('/') + 1);
        if (shell) {
            List<Entry> l = ls("-d" + (follow ? "L" : "") + " -- " + q(path));
            if (l.isEmpty()) throw new FileNotFoundException(display(path));
            l.get(0).name = name;
            return l.get(0);
        }
        Entry e = conv(name, sftp(path, c -> follow ? c.stat(esc(path)) : c.lstat(esc(path))), null);
        if (e.isLink()) try { e.link = sftp(path, c -> c.readlink(esc(path))); e.linkToDir = sftp(path, c -> c.stat(esc(path))).isDir(); } catch (IOException x) { e.broken = true; }
        return e;
    }

    @Override public InputStream read(String path, long offset) throws IOException {
        try {
            if (shell) {
                ChannelExec ch = (ChannelExec) session.openChannel("exec");
                ch.setCommand(offset > 0 ? "tail -c +" + (offset + 1) + " -- " + q(path) : "cat -- " + q(path));
                InputStream in = ch.getInputStream();
                ch.connect(20000);
                return new FilterInputStream(in) { @Override public void close() throws IOException { super.close(); ch.disconnect(); } };
            }
            ChannelSftp c = take();
            InputStream in = c.get(esc(path), null, offset);
            return new FilterInputStream(in) {
                boolean done;
                @Override public void close() throws IOException { if (!done) { done = true; super.close(); give(c); } }
            };
        } catch (SftpException e) { throw map(path, e); }
        catch (JSchException e) { throw new IOException("SSH: " + e.getMessage(), e); }
    }

    @Override public OutputStream write(String path, boolean append) throws IOException {
        try {
            if (shell) {
                ChannelExec ch = (ChannelExec) session.openChannel("exec");
                ch.setCommand("cat " + (append ? ">>" : ">") + " " + q(path));
                OutputStream out = ch.getOutputStream();
                ch.connect(20000);
                return new FilterOutputStream(out) {
                    @Override public void write(byte[] b, int o, int n) throws IOException { out.write(b, o, n); }
                    @Override public void close() throws IOException {
                        out.close(); waitFor(ch);
                        int s = ch.getExitStatus();
                        ch.disconnect();
                        if (s > 0) throw new IOException("Cannot write " + display(path));
                    }
                };
            }
            ChannelSftp c = take();
            OutputStream out = c.put(esc(path), append ? ChannelSftp.APPEND : ChannelSftp.OVERWRITE);
            return new FilterOutputStream(out) {
                boolean done;
                @Override public void write(byte[] b, int o, int n) throws IOException { out.write(b, o, n); }
                @Override public void close() throws IOException { if (!done) { done = true; out.close(); give(c); } }
            };
        } catch (SftpException e) { throw map(path, e); }
        catch (JSchException e) { throw new IOException("SSH: " + e.getMessage(), e); }
    }

    private void run(String path, String cmd, Op<Object> op) throws IOException { if (shell) exec(cmd, null); else sftp(path, op); }

    @Override public void mkdir(String p) throws IOException { run(p, "mkdir -- " + q(p), c -> { c.mkdir(p); return null; }); }
    @Override public void delete(String p, boolean dir) throws IOException {
        run(p, (dir ? "rmdir -- " : "rm -f -- ") + q(p), c -> { if (dir) c.rmdir(esc(p)); else c.rm(esc(p)); return null; });
    }
    @Override public void rename(String a, String b) throws IOException { run(a, "mv -f -- " + q(a) + " " + q(b), c -> { c.rename(esc(a), esc(b)); return null; }); }
    @Override public void chmod(String p, int m) throws IOException { run(p, "chmod " + Integer.toOctalString(m & 07777) + " -- " + q(p), c -> { c.chmod(m & 07777, esc(p)); return null; }); }
    @Override public void symlink(String p, String t) throws IOException { run(p, "ln -s -- " + q(t) + " " + q(p), c -> { c.symlink(t, p); return null; }); }
    @Override public void hardlink(String p, String e) throws IOException { run(p, "ln -- " + q(e) + " " + q(p), c -> { c.hardlink(e, p); return null; }); }
    @Override public void setTimes(String p, long m, long a) throws IOException {
        run(p, "touch -m -d @" + m / 1000 + " -- " + q(p) + " 2>/dev/null; true", c -> { c.setMtime(esc(p), (int) (m / 1000)); return null; });
    }
    @Override public void chown(String p, String o, String g) throws IOException {
        if (o != null && !o.isEmpty()) run(p, "chown -h " + q(o) + " " + q(p), c -> { c.chown(id(o), esc(p)); return null; });
        if (g != null && !g.isEmpty()) run(p, "chgrp -h " + q(g) + " " + q(p), c -> { c.chgrp(id(g), esc(p)); return null; });
    }
    private static int id(String s) throws IOException { try { return Integer.parseInt(s); } catch (NumberFormatException e) { throw new IOException("SFTP needs numeric owner and group ids"); } }

    @Override public long[] space(String path) {
        if (shell) return null;
        try { return sftp(path, c -> { SftpStatVFS v = c.statVFS(path); return new long[]{v.getAvail() * 1024, v.getSize() * 1024}; }); } catch (IOException | RuntimeException e) { return null; }
    }

    @Override public void close() { session.disconnect(); }
}
