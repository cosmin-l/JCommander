package commander.vfs;

import commander.Config;
import java.io.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;

/** The host file system. On Windows a path looks like "C:/dir/file" or "//server/share/file". */
public final class LocalFs extends Vfs {
    public static final LocalFs I = new LocalFs();
    private static final boolean UNIX = FileSystems.getDefault().supportedFileAttributeViews().contains("unix");
    private final Map<Integer, String> users = new HashMap<>(), groups = new HashMap<>();

    public static String from(Path p) {
        String s = p.toAbsolutePath().normalize().toString();
        if (Config.WINDOWS) s = s.replace('\\', '/');
        return s;
    }

    public static Path to(String p) { return Path.of(Config.WINDOWS ? p.replace('/', '\\') : p); }

    @Override public boolean isLocal() { return true; }
    @Override public String display(String p) { return Config.WINDOWS ? p.replace('/', '\\') : p; }

    @Override public String parent(String p) {
        Path q = to(p).getParent();
        return q == null ? null : from(q);
    }

    @Override public List<Entry> list(String path) throws IOException {
        List<Entry> r = new ArrayList<>();
        try (DirectoryStream<Path> d = Files.newDirectoryStream(to(path))) {
            for (Path p : d) {
                try { r.add(entry(p, false)); }
                catch (IOException | RuntimeException e) { Entry x = new Entry(p.getFileName().toString()); x.mode = Entry.S_IFREG; r.add(x); }
            }
        } catch (DirectoryIteratorException e) { throw e.getCause(); }
        return r;
    }

    @Override public Entry stat(String path, boolean follow) throws IOException {
        try { return entry(to(path), follow); }
        catch (NoSuchFileException e) { throw new FileNotFoundException(display(path)); }
        catch (InvalidPathException e) { throw new IOException("Invalid file name: " + path); }
    }

    private Entry entry(Path p, boolean follow) throws IOException {
        Path fn = p.getFileName();
        Entry e = new Entry(fn == null ? p.toString() : fn.toString());
        LinkOption[] lo = follow ? new LinkOption[0] : new LinkOption[]{LinkOption.NOFOLLOW_LINKS};
        if (UNIX) {
            Map<String, Object> a = Files.readAttributes(p, "unix:mode,ino,uid,gid,nlink,size,lastModifiedTime,lastAccessTime,ctime", lo);
            e.mode = (Integer) a.get("mode");
            e.ino = ((Number) a.get("ino")).longValue();
            e.uid = (Integer) a.get("uid"); e.gid = (Integer) a.get("gid");
            e.nlink = (Integer) a.get("nlink");
            e.size = (Long) a.get("size");
            e.mtime = ((FileTime) a.get("lastModifiedTime")).toMillis();
            e.atime = ((FileTime) a.get("lastAccessTime")).toMillis();
            e.ctime = ((FileTime) a.get("ctime")).toMillis();
            synchronized (users) {
                String u = users.get(e.uid), g = groups.get(e.gid);
                if (u == null || g == null) {
                    try {
                        PosixFileAttributes pa = Files.readAttributes(p, PosixFileAttributes.class, lo);
                        users.put(e.uid, u = pa.owner().getName());
                        groups.put(e.gid, g = pa.group().getName());
                    } catch (IOException x) { u = "" + e.uid; g = "" + e.gid; }
                }
                e.owner = u; e.group = g;
            }
        } else {
            BasicFileAttributes b;
            boolean ro = false;
            if (Config.WINDOWS) { DosFileAttributes d = Files.readAttributes(p, DosFileAttributes.class, lo); ro = d.isReadOnly(); b = d; e.hidden(d.isHidden() || d.isSystem()); }
            else b = Files.readAttributes(p, BasicFileAttributes.class, lo);
            boolean junction = b.isOther() && Files.isDirectory(p);
            String n = e.name.toLowerCase();
            boolean x = n.endsWith(".exe") || n.endsWith(".bat") || n.endsWith(".cmd") || n.endsWith(".com") || n.endsWith(".ps1");
            e.mode = b.isSymbolicLink() || junction && !follow ? Entry.S_IFLNK | 0777 : b.isDirectory() || junction ? Entry.S_IFDIR | (ro ? 0555 : 0755) : Entry.S_IFREG | (ro ? 0444 : 0644) | (x ? 0111 : 0);
            e.size = b.isDirectory() ? 0 : b.size();
            e.mtime = b.lastModifiedTime().toMillis();
            e.atime = b.lastAccessTime().toMillis();
            e.ctime = b.creationTime().toMillis();
        }
        if (e.isLink()) {
            try { e.link = Files.readSymbolicLink(p).toString(); }
            catch (IOException | UnsupportedOperationException x) { try { e.link = p.toRealPath().toString(); } catch (IOException y) { e.link = "?"; } }
            e.linkToDir = Files.isDirectory(p);
            e.broken = !Files.exists(p);
            if (!e.linkToDir && !e.broken) e.linkExec = Config.WINDOWS ? e.name.toLowerCase().matches(".*\\.(exe|bat|cmd|com)") : Files.isExecutable(p);
        }
        return e;
    }

    @Override public InputStream read(String path, long offset) throws IOException {
        try {
            FileInputStream in = new FileInputStream(to(path).toFile());
            if (offset > 0) in.getChannel().position(offset);
            return in;
        } catch (FileNotFoundException e) { throw explain(path, e); }
    }

    private IOException explain(String path, IOException e) {
        Path p = to(path);
        if (Files.exists(p) && !Files.isReadable(p)) return new AccessDeniedException(display(path));
        return e;
    }

    @Override public OutputStream write(String path, boolean append) throws IOException { return new FileOutputStream(to(path).toFile(), append); }
    @Override public void mkdir(String path) throws IOException {
        try { Files.createDirectory(to(path)); }
        catch (FileAlreadyExistsException e) { throw new IOException("Already exists: " + display(path)); }
        catch (NoSuchFileException e) { throw new FileNotFoundException("No such directory: " + display(parentOf(path))); }
    }

    @Override public void delete(String path, boolean dir) throws IOException {
        Path p = to(path);
        try { Files.delete(p); }
        catch (AccessDeniedException e) {
            DosFileAttributeView v = Config.WINDOWS ? Files.getFileAttributeView(p, DosFileAttributeView.class, LinkOption.NOFOLLOW_LINKS) : null;
            if (v == null || !v.readAttributes().isReadOnly()) throw e;
            v.setReadOnly(false);
            Files.delete(p);
        }
    }

    @Override public void rename(String a, String b) throws IOException {
        // Plain rename only: a cross-device move has to go through the copy engine to report progress.
        Path f = to(a), t = to(b);
        try { Files.move(f, t, StandardCopyOption.ATOMIC_MOVE); }
        catch (AtomicMoveNotSupportedException e) { throw new CrossDevice(); }
    }

    /** Signals that the engine has to copy and delete instead. */
    public static final class CrossDevice extends IOException { CrossDevice() { super("Cross-device move"); } }

    @Override public void setTimes(String path, long mtime, long atime) throws IOException {
        Files.getFileAttributeView(to(path), BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS)
            .setTimes(FileTime.fromMillis(mtime), atime > 0 ? FileTime.fromMillis(atime) : null, null);
    }

    @Override public void chmod(String path, int mode) throws IOException {
        if (UNIX) Files.setAttribute(to(path), "unix:mode", mode & 07777);
        else to(path).toFile().setWritable((mode & 0200) != 0);
    }

    @Override public void chown(String path, String owner, String group) throws IOException {
        Path p = to(path);
        UserPrincipalLookupService ls = p.getFileSystem().getUserPrincipalLookupService();
        if (owner != null && !owner.isEmpty()) Files.getFileAttributeView(p, FileOwnerAttributeView.class, LinkOption.NOFOLLOW_LINKS).setOwner(ls.lookupPrincipalByName(owner));
        if (group != null && !group.isEmpty()) {
            PosixFileAttributeView v = Files.getFileAttributeView(p, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (v != null) v.setGroup(ls.lookupPrincipalByGroupName(group));
        }
    }

    @Override public void symlink(String path, String target) throws IOException {
        try { Files.createSymbolicLink(to(path), Path.of(target)); }
        catch (FileSystemException e) {
            if (Config.WINDOWS && !(e instanceof FileAlreadyExistsException)) throw new IOException("Cannot create the link. Windows needs Developer Mode or administrator rights for symbolic links. (" + e.getReason() + ")");
            throw e;
        }
    }

    @Override public void special(String path, String source) throws IOException {
        if (Config.WINDOWS) throw unsupported("special files");
        // "cp -a" recreates fifos and devices without reading them
        Process p = new ProcessBuilder("cp", "-a", source, path).redirectErrorStream(true).start();
        String o = new String(p.getInputStream().readAllBytes()).strip();
        try { if (p.waitFor() != 0) throw new IOException(o); } catch (InterruptedException e) { throw new InterruptedIOException(); }
    }

    @Override public void hardlink(String path, String existing) throws IOException { Files.createLink(to(path), to(existing)); }

    @Override public long[] space(String path) {
        try { FileStore s = Files.getFileStore(to(path)); return new long[]{s.getUsableSpace(), s.getTotalSpace()}; } catch (IOException | RuntimeException e) { return null; }
    }
}
