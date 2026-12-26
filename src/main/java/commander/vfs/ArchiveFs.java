package commander.vfs;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.Deflater;
import org.apache.commons.compress.archivers.ArchiveEntry;
import org.apache.commons.compress.archivers.ArchiveInputStream;
import org.apache.commons.compress.archivers.ar.*;
import org.apache.commons.compress.archivers.arj.*;
import org.apache.commons.compress.archivers.cpio.*;
import org.apache.commons.compress.archivers.sevenz.*;
import org.apache.commons.compress.archivers.tar.*;
import org.apache.commons.compress.archivers.zip.*;
import org.apache.commons.compress.compressors.*;

/**
 * Archives as directories. Zip, tar (also compressed), 7z and cpio can be modified: changes are collected
 * and written by {@link #flush()} into a new file that then replaces the original.
 */
public final class ArchiveFs extends TreeFs {
    public enum Type { ZIP, TAR, SEVENZ, CPIO, AR, DEB, RPM, ARJ, ISO, SINGLE }

    private final Type type;
    /** Compressor name understood by commons-compress, or null. */
    private String comp;
    private File file;
    private final boolean fileIsTemp;
    private final List<Closeable> open = new ArrayList<>();
    private final List<File> temps = new ArrayList<>();

    public static Type detect(String name) {
        String n = name.toLowerCase();
        if (n.matches(".*\\.(zip|jar|war|ear|apk|xpi|epub|docx|xlsx|pptx|odt|ods|odp|odg|aar|whl|nupkg|vsix|kmz|cbz|ipa|jmod)")) return Type.ZIP;
        if (n.matches(".*(\\.tar(\\.(gz|bz2|xz|lzma|zst|lz4|z))?|\\.t(gz|bz2|bz|xz|zst|lz|az)|\\.crate|\\.gem|\\.cbt)")) return Type.TAR;
        if (n.matches(".*\\.(7z|cb7)")) return Type.SEVENZ;
        if (n.matches(".*\\.cpio(\\.(gz|bz2|xz|lzma|zst))?")) return Type.CPIO;
        if (n.matches(".*\\.(ar|a|lib)")) return Type.AR;
        if (n.matches(".*\\.(deb|udeb|ipk)")) return Type.DEB;
        if (n.matches(".*\\.rpm")) return Type.RPM;
        if (n.matches(".*\\.arj")) return Type.ARJ;
        if (n.matches(".*\\.iso")) return Type.ISO;
        if (n.matches(".*\\.(gz|bz2|xz|lzma|zst|lz4|z)")) return Type.SINGLE;
        return null;
    }

    public ArchiveFs(VPath origin, Type type) throws IOException {
        super(origin, "u" + type.name().toLowerCase());
        this.type = type;
        if (origin.isLocal()) { file = origin.file(); fileIsTemp = false; }
        else { file = temp(); fileIsTemp = true; try (InputStream in = origin.read(); OutputStream o = new FileOutputStream(file)) { in.transferTo(o); } }
        try { load(); } catch (RuntimeException e) { release(); throw new IOException("Cannot read archive: " + e.getMessage(), e); } catch (IOException e) { release(); throw e; }
    }

    private java.nio.charset.Charset names = java.nio.charset.StandardCharsets.UTF_8;
    @Override public java.nio.charset.Charset names() { return type == Type.ZIP || type == Type.TAR || type == Type.CPIO ? names : null; }
    @Override public void names(java.nio.charset.Charset c) throws IOException {
        if (names() == null) super.names(c);
        if (dirty) throw new IOException("The archive has unsaved changes");
        names = c;
        release();
        load();
    }

    private File temp() throws IOException { File t = File.createTempFile("cmdr", null); t.deleteOnExit(); temps.add(t); return t; }

    private void release() {
        for (Closeable c : open) try { c.close(); } catch (IOException ignored) { }
        open.clear();
    }

    /** Uncompresses if a known signature is found and remembers the compressor. */
    private InputStream plain(InputStream raw) throws IOException {
        BufferedInputStream in = raw instanceof BufferedInputStream b ? b : new BufferedInputStream(raw, 1 << 16);
        try {
            String c = null;
            in.mark(16);
            byte[] sig = in.readNBytes(6);
            in.reset();
            if (sig.length == 0) return in;
            try { c = CompressorStreamFactory.detect(in); } catch (CompressorException ignored) { }
            if (c == null) return in;
            if (CompressorStreamFactory.LZMA.equals(c) && !origin.name().toLowerCase().contains("lzma") && !origin.name().toLowerCase().endsWith("deb")) return in;
            comp = c;
            return new BufferedInputStream(new CompressorStreamFactory(true).createCompressorInputStream(c, in), 1 << 16);
        } catch (CompressorException e) { throw new IOException(e.getMessage(), e); }
    }

    private void load() throws IOException {
        root = new Node(Entry.dir("/"));
        if (file.length() == 0 && (type == Type.ZIP || type == Type.TAR || type == Type.SEVENZ || type == Type.CPIO)) return;   // a new archive
        switch (type) {
            case ZIP -> loadZip();
            case TAR -> loadTar(new FileInputStream(file), "");
            case SEVENZ -> load7z();
            case CPIO -> { try (InputStream in = plain(new FileInputStream(file))) { spool(new CpioArchiveInputStream(in, names.name()), ""); } }
            case AR -> { try (InputStream in = new BufferedInputStream(new FileInputStream(file))) { spool(new ArArchiveInputStream(in), ""); } }
            case ARJ -> { try (InputStream in = new BufferedInputStream(new FileInputStream(file))) { spool(new ArjArchiveInputStream(in), ""); } catch (org.apache.commons.compress.archivers.ArchiveException e) { throw new IOException(e.getMessage(), e); } }
            case DEB -> loadDeb();
            case RPM -> loadRpm();
            case ISO -> open.add(new Iso9660(file, (p, e, o) -> add(p, e, o::open)));
            case SINGLE -> {
                String n = origin.name().replaceFirst("\\.[^.]*$", "");
                Entry e = new Entry(n);
                Entry o = origin.stat(true);
                e.mtime = o.mtime;
                File t = temp();
                try (InputStream in = plain(new FileInputStream(file)); OutputStream out = new FileOutputStream(t)) { in.transferTo(out); }
                e.size = t.length();
                add(n, e, () -> new FileInputStream(t));
            }
        }
    }

    private void loadZip() throws IOException {
        ZipFile z = ZipFile.builder().setFile(file).setCharset(names).setUseUnicodeExtraFields(true).get();
        open.add(z);
        for (Enumeration<ZipArchiveEntry> en = z.getEntries(); en.hasMoreElements(); ) {
            ZipArchiveEntry a = en.nextElement();
            Entry e = new Entry("");
            int um = a.getUnixMode();
            e.mode = a.isDirectory() ? Entry.S_IFDIR | (um != 0 ? um & 07777 : 0755) : a.isUnixSymlink() ? Entry.S_IFLNK | 0777 : Entry.S_IFREG | (um != 0 ? um & 07777 : 0644);
            e.size = Math.max(0, a.getSize());
            e.mtime = e.atime = e.ctime = a.getTime();
            if (a.isUnixSymlink()) e.link = z.getUnixSymlink(a);
            add(a.getName(), e, () -> z.getInputStream(a));
        }
    }

    private void loadTar(InputStream raw, String prefix) throws IOException {
        File t = file;
        boolean direct;
        try (InputStream in = plain(raw)) {
            direct = comp == null && prefix.isEmpty();
            if (!direct) { t = temp(); try (OutputStream o = new FileOutputStream(t)) { in.transferTo(o); } }
        }
        if (t.length() == 0) return;
        TarFile tf = new TarFile(t, names.name());
        open.add(tf);
        for (TarArchiveEntry a : tf.getEntries()) {
            if (a.isGlobalPaxHeader()) continue;
            Entry e = new Entry("");
            int type = a.isDirectory() ? Entry.S_IFDIR : a.isSymbolicLink() ? Entry.S_IFLNK : a.isFIFO() ? Entry.S_IFIFO : a.isCharacterDevice() ? Entry.S_IFCHR : a.isBlockDevice() ? Entry.S_IFBLK : Entry.S_IFREG;
            e.mode = type | a.getMode() & 07777;
            e.size = a.getRealSize();
            e.mtime = e.atime = e.ctime = a.getLastModifiedDate().getTime();
            e.uid = (int) a.getLongUserId(); e.gid = (int) a.getLongGroupId();
            e.owner = a.getUserName().isEmpty() ? "" + e.uid : a.getUserName();
            e.group = a.getGroupName().isEmpty() ? "" + e.gid : a.getGroupName();
            if (a.isSymbolicLink()) e.link = a.getLinkName();
            if (a.isLink()) {
                Node to = find("/" + prefix + a.getLinkName().replaceFirst("^\\./", ""));
                if (to != null) { e.size = to.e.size; add(prefix + a.getName(), e, to.src); }
                continue;
            }
            add(prefix + a.getName(), e, () -> tf.getInputStream(a));
        }
    }

    private void load7z() throws IOException {
        SevenZFile z = SevenZFile.builder().setFile(file).get();
        open.add(z);
        for (SevenZArchiveEntry a : z.getEntries()) {
            Entry e = new Entry("");
            e.mode = a.isDirectory() ? Entry.S_IFDIR | 0755 : Entry.S_IFREG | 0644;
            if (a.getHasWindowsAttributes() && (a.getWindowsAttributes() & 0x8000) != 0) {
                int m = a.getWindowsAttributes() >>> 16;
                if ((m & Entry.S_IFMT) != 0 && (m & Entry.S_IFMT) != Entry.S_IFLNK) e.mode = m;
            }
            e.size = a.getSize();
            if (a.getHasLastModifiedDate()) e.mtime = e.atime = e.ctime = a.getLastModifiedTime().toMillis();
            if (a.getName() != null) add(a.getName(), e, () -> z.getInputStream(a));
        }
    }

    /** Copies the contents of a stream-only archive into one temporary file with random access. */
    private void spool(ArchiveInputStream<?> in, String prefix) throws IOException {
        File t = temp();
        long pos = 0;
        try (OutputStream o = new BufferedOutputStream(new FileOutputStream(t), 1 << 16)) {
            for (ArchiveEntry a; (a = in.getNextEntry()) != null; ) {
                Entry e = new Entry("");
                e.mode = a.isDirectory() ? Entry.S_IFDIR | 0755 : Entry.S_IFREG | 0644;
                if (a instanceof CpioArchiveEntry c) { e.mode = (int) c.getMode(); e.uid = (int) c.getUID(); e.gid = (int) c.getGID(); e.owner = "" + e.uid; e.group = "" + e.gid; }
                if (a instanceof ArArchiveEntry r) e.mode = Entry.S_IFREG | r.getMode() & 07777;
                try { e.mtime = e.atime = e.ctime = a.getLastModifiedDate().getTime(); } catch (RuntimeException ignored) { }
                if (e.isLink()) { e.link = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8); e.size = e.link.length(); add(prefix + a.getName(), e, null); continue; }
                long start = pos, n = e.isRealDir() ? 0 : in.transferTo(o);
                pos += n;
                e.size = n;
                add(prefix + a.getName(), e, () -> slice(t, start, n));
            }
        }
    }

    static InputStream slice(File f, long start, long len) throws IOException {
        FileInputStream in = new FileInputStream(f);
        in.getChannel().position(start);
        return new BufferedInputStream(new FilterInputStream(in) {
            long left = len;
            @Override public int read() throws IOException { if (left <= 0) return -1; int r = super.read(); if (r >= 0) left--; return r; }
            @Override public int read(byte[] b, int o, int n) throws IOException {
                if (left <= 0) return -1;
                int r = in.read(b, o, (int) Math.min(n, left));
                if (r > 0) left -= r;
                return r;
            }
            @Override public boolean markSupported() { return false; }
            @Override public int available() { return (int) Math.min(left, Integer.MAX_VALUE); }
        });
    }

    private void loadDeb() throws IOException {
        try (ArArchiveInputStream in = new ArArchiveInputStream(new BufferedInputStream(new FileInputStream(file)))) {
            for (ArArchiveEntry a; (a = in.getNextEntry()) != null; ) {
                String n = a.getName();
                InputStream keep = new FilterInputStream(in) { @Override public void close() { } };
                if (n.startsWith("data.tar")) loadTar(keep, "CONTENTS/");
                else if (n.startsWith("control.tar")) loadTar(keep, "DEBIAN/");
                comp = null;
            }
        }
    }

    private void loadRpm() throws IOException {
        try (InputStream in = new BufferedInputStream(new FileInputStream(file), 1 << 16)) {
            in.skipNBytes(96);
            for (int i = 0; i < 2; i++) {                    // signature header, main header
                byte[] h = in.readNBytes(16);
                if (h.length < 16 || (h[0] & 255) != 0x8e || (h[1] & 255) != 0xad) throw new IOException("Not an RPM package");
                DataInputStream d = new DataInputStream(new ByteArrayInputStream(h, 8, 8));
                long n = d.readInt() * 16L + d.readInt();
                in.skipNBytes(n);
                if (i == 0) in.skipNBytes((8 - n % 8) % 8);
            }
            spool(new CpioArchiveInputStream(plain(in), "UTF-8"), "CONTENTS/");
        }
    }

    // ---- writing ----

    @Override protected void writable() throws IOException {
        if (type != Type.ZIP && type != Type.TAR && type != Type.SEVENZ && type != Type.CPIO) super.writable();
        if (origin.isLocal() && !Files.isWritable(origin.nio())) throw new AccessDeniedException(origin.toString());
    }

    private interface Sink { void put(String path, Node n) throws IOException; }

    private void walk(Node d, String prefix, Sink s) throws IOException {
        for (Node n : d.kids.values()) {
            if (n.kids != null) { s.put(prefix + n.e.name + "/", n); walk(n, prefix + n.e.name + "/", s); }
            else s.put(prefix + n.e.name, n);
        }
    }

    @Override public synchronized void flush() throws IOException {
        if (!dirty) return;
        File out = origin.isLocal() ? File.createTempFile(".cmdr", ".tmp", file.getAbsoluteFile().getParentFile()) : temp();
        boolean ok = false;
        try { save(out); ok = true; } finally { if (!ok) out.delete(); }
        release();
        if (origin.isLocal()) {
            try { Files.setPosixFilePermissions(out.toPath(), Files.getPosixFilePermissions(file.toPath())); } catch (UnsupportedOperationException | IOException ignored) { }
            Files.move(out.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } else {
            try (InputStream in = new FileInputStream(out); OutputStream o = origin.write()) { in.transferTo(o); }
            origin.fs().flush();
            file = out;
        }
        dirty = false;
        load();
    }

    private void save(File out) throws IOException {
        switch (type) {
            case ZIP -> {
                try (ZipArchiveOutputStream z = new ZipArchiveOutputStream(out)) {
                    z.setLevel(Deflater.DEFAULT_COMPRESSION);
                    walk(root, "", (p, n) -> {
                        ZipArchiveEntry a = new ZipArchiveEntry(p);
                        a.setTime(n.e.mtime);
                        a.setUnixMode(n.e.mode);
                        z.putArchiveEntry(a);
                        if (n.e.isLink()) z.write(n.e.link.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        else if (n.kids == null) copy(n, z);
                        z.closeArchiveEntry();
                    });
                }
            }
            case TAR -> {
                try (TarArchiveOutputStream t = new TarArchiveOutputStream(pack(new BufferedOutputStream(new FileOutputStream(out), 1 << 16)), "UTF-8")) {
                    t.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
                    t.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX);
                    t.setAddPaxHeadersForNonAsciiNames(true);
                    walk(root, "", (p, n) -> {
                        TarArchiveEntry a = n.e.isLink() ? new TarArchiveEntry(p, TarConstants.LF_SYMLINK) : new TarArchiveEntry(p);
                        if (n.e.isLink()) a.setLinkName(n.e.link);
                        a.setMode(n.e.mode & 07777);
                        a.setModTime(n.e.mtime);
                        if (n.e.uid >= 0) { a.setUserId(n.e.uid); a.setGroupId(n.e.gid); a.setUserName(n.e.owner); a.setGroupName(n.e.group); }
                        if (n.kids == null && !n.e.isLink()) a.setSize(n.e.size);
                        t.putArchiveEntry(a);
                        if (n.kids == null && !n.e.isLink()) copy(n, t);
                        t.closeArchiveEntry();
                    });
                }
            }
            case SEVENZ -> {
                try (SevenZOutputFile z = new SevenZOutputFile(out)) {
                    walk(root, "", (p, n) -> {
                        SevenZArchiveEntry a = new SevenZArchiveEntry();
                        a.setName(n.kids != null ? p.substring(0, p.length() - 1) : p);
                        a.setDirectory(n.kids != null);
                        a.setLastModifiedDate(new Date(n.e.mtime));
                        z.putArchiveEntry(a);
                        if (n.kids == null) try (InputStream in = open(n)) { z.write(in); }
                        z.closeArchiveEntry();
                    });
                }
            }
            case CPIO -> {
                try (CpioArchiveOutputStream c = new CpioArchiveOutputStream(pack(new BufferedOutputStream(new FileOutputStream(out))), CpioConstants.FORMAT_NEW, CpioConstants.BLOCK_SIZE, names.name())) {
                    long[] ino = {1};
                    walk(root, "", (p, n) -> {
                        CpioArchiveEntry a = new CpioArchiveEntry(n.kids != null ? p.substring(0, p.length() - 1) : p);
                        byte[] l = n.e.isLink() ? n.e.link.getBytes(java.nio.charset.StandardCharsets.UTF_8) : null;
                        a.setMode(n.e.mode); a.setTime(n.e.mtime / 1000); a.setInode(ino[0]++);
                        a.setSize(n.kids != null ? 0 : l != null ? l.length : n.e.size);
                        c.putArchiveEntry(a);
                        if (l != null) c.write(l); else if (n.kids == null) copy(n, c);
                        c.closeArchiveEntry();
                    });
                }
            }
            default -> writable();
        }
    }

    private void copy(Node n, OutputStream o) throws IOException { try (InputStream in = open(n)) { in.transferTo(o); } }

    private OutputStream pack(OutputStream o) throws IOException {
        String c = comp;
        if (c == null && file.length() == 0) {               // new archive: choose the compressor by extension
            String n = origin.name().toLowerCase();
            c = n.endsWith("gz") ? "gz" : n.endsWith("bz2") || n.endsWith("tbz") ? "bzip2" : n.endsWith("xz") ? "xz" : n.endsWith("zst") ? "zstd" : null;
        }
        if (c == null) return o;
        try { return new CompressorStreamFactory().createCompressorOutputStream(c, o); }
        catch (CompressorException e) { throw new IOException("Cannot write " + c + " data: " + e.getMessage(), e); }
    }

    @Override public void close() { release(); for (File t : temps) t.delete(); }
}
