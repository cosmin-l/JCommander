package commander.vfs;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Read-only trees produced by other programs: git revisions and the package databases of dpkg and rpm. */
public final class CommandFs extends TreeFs {
    private final String prefix;
    private final File dir;

    /** Scheme gitfs (with a revision and a directory inside a working copy), dpkg or rpms. */
    public CommandFs(String scheme, String rev, VPath where) throws IOException {
        super(scheme.equals("gitfs") ? VPath.local(repository(where)).child(".git") : null, scheme);
        if (scheme.equals("gitfs")) {
            dir = origin.parent().file();
            prefix = "gitfs://" + rev + "@" + dir;
            git(rev);
        } else {
            dir = null;
            prefix = scheme + "://";
            if (ExternalFs.which(scheme.equals("dpkg") ? "dpkg-query" : "rpm") == null) throw new IOException("This system has no " + (scheme.equals("dpkg") ? "dpkg" : "rpm") + " package database");
            packages(scheme.equals("dpkg"));
        }
    }

    private static String repository(VPath w) throws IOException {
        if (!w.isLocal()) throw new IOException("Start from a directory of a local git working copy");
        return text(w.file(), "git", "rev-parse", "--show-toplevel").strip();
    }

    private static Process start(File dir, String... cmd) throws IOException {
        ProcessBuilder b = new ProcessBuilder(cmd).directory(dir).redirectError(ProcessBuilder.Redirect.DISCARD);
        b.environment().put("LC_ALL", "C.UTF-8");
        Process p = b.start();
        p.getOutputStream().close();
        return p;
    }

    private static String text(File dir, String... cmd) throws IOException {
        Process p = start(dir, cmd);
        String s = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        try { if (p.waitFor() != 0) throw new IOException(String.join(" ", cmd) + " failed"); } catch (InterruptedException e) { throw new InterruptedIOException(); }
        return s;
    }

    private void git(String rev) throws IOException {
        if (rev.startsWith("-")) throw new IOException("Invalid revision: " + rev);
        String id = text(dir, "git", "rev-parse", "--verify", rev + "^{commit}").strip();
        long time = Long.parseLong(text(dir, "git", "show", "-s", "--format=%ct", id).strip()) * 1000;
        for (String l : text(dir, "git", "ls-tree", "-r", "-l", "-z", "--full-tree", id).split("\0")) {
            int t = l.indexOf('\t');
            if (t < 0) continue;
            String[] m = l.substring(0, t).trim().split("\\s+");
            if (!m[1].equals("blob")) continue;
            Entry e = new Entry("");
            e.mode = Integer.parseInt(m[0], 8);
            e.size = Long.parseLong(m[3]);
            e.mtime = e.atime = e.ctime = time;
            if (e.isLink()) e.link = text(dir, "git", "cat-file", "blob", m[2]);
            add(l.substring(t + 1), e, () -> start(dir, "git", "cat-file", "blob", m[2]).getInputStream());
        }
    }

    private void packages(boolean deb) throws IOException {
        String out = deb ? text(null, "dpkg-query", "-W", "-f=${Package}\\t${Version}\\t${Architecture}\\t${Installed-Size}\\t${Section}\\t${db-fsys:Last-Modified}\\n")
            : text(null, "rpm", "-qa", "--qf", "%{NAME}\\t%{VERSION}-%{RELEASE}\\t%{ARCH}\\t%{SIZE}\\t%{GROUP}\\t%{INSTALLTIME}\\n");
        for (String l : out.split("\n")) {
            String[] c = l.split("\t", -1);
            if (c.length < 6 || c[0].isEmpty()) continue;
            Entry e = new Entry("");
            e.mode = Entry.S_IFREG | 0444;
            try { e.size = Long.parseLong(c[3]) * (deb ? 1024 : 1); } catch (NumberFormatException ignored) { }
            try { e.mtime = e.atime = e.ctime = Long.parseLong(c[5].trim()) * 1000; } catch (NumberFormatException ignored) { }
            String section = c[4].isEmpty() || c[4].equals("Unspecified") ? "other" : c[4], id = c[0];
            add(section + "/" + c[0] + "_" + c[1].replace('/', '_') + "_" + c[2] + (deb ? ".deb" : ".rpm") + ".info", e, () -> new ByteArrayInputStream((deb
                ? text(null, "dpkg-query", "-s", id) + "\nInstalled files:\n" + text(null, "dpkg-query", "-L", id)
                : text(null, "rpm", "-qi", id) + "\nInstalled files:\n" + text(null, "rpm", "-ql", id)).getBytes(StandardCharsets.UTF_8)));
        }
    }

    @Override public String display(String p) { return prefix + "!" + p; }
    @Override protected void writable() throws IOException { throw new IOException("This is a read-only view"); }
}
