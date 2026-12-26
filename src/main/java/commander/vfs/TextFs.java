package commander.vfs;

import java.io.*;
import java.nio.charset.*;
import java.util.*;
import java.util.regex.*;

/** Text files that contain other files: patches, mailboxes and recursive directory listings. Read-only. */
public final class TextFs extends TreeFs {
    public enum Type { PATCH, MBOX, LSLR }
    private final File file;
    private final Type type;

    public static Type detect(String name) {
        String n = name.toLowerCase();
        if (n.matches(".*\\.(patch|diff)(\\.(gz|bz2|xz|zst))?")) return Type.PATCH;
        if (n.matches(".*\\.(mbox|mbx)(\\.(gz|bz2|xz|zst))?")) return Type.MBOX;
        if (n.matches("(.*\\.)?ls-?lr(\\.(gz|bz2|xz|zst|txt))?")) return Type.LSLR;
        return null;
    }

    public TextFs(VPath origin, Type type) throws IOException {
        super(origin, "u" + type.name().toLowerCase());
        this.type = type;
        if (origin.isLocal() && !origin.name().toLowerCase().matches(".*\\.(gz|bz2|xz|zst)")) file = origin.file();
        else {
            file = File.createTempFile("cmdr", null);
            file.deleteOnExit();
            try (InputStream raw = new BufferedInputStream(origin.read()); OutputStream o = new FileOutputStream(file)) {
                InputStream in = raw;
                try { in = new org.apache.commons.compress.compressors.CompressorStreamFactory(true).createCompressorInputStream(raw); }
                catch (org.apache.commons.compress.compressors.CompressorException ignored) { }
                in.transferTo(o);
            }
        }
        Lines l = new Lines(file);
        try { switch (type) { case PATCH -> patch(l); case MBOX -> mbox(l); case LSLR -> listing(l); } } finally { l.in.close(); }
    }

    /** Reads lines and remembers where they start. */
    private static final class Lines {
        final InputStream in;
        long start, next;
        final ByteArrayOutputStream b = new ByteArrayOutputStream();
        Lines(File f) throws IOException { in = new BufferedInputStream(new FileInputStream(f), 1 << 16); }
        String next() throws IOException {
            start = next;
            b.reset();
            int c;
            while ((c = in.read()) >= 0) { next++; if (c == '\n') break; if (b.size() < 1 << 16) b.write(c); }
            if (c < 0 && next == start) return null;
            String s;
            try { s = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(b.toByteArray())).toString(); } catch (CharacterCodingException e) { s = b.toString(StandardCharsets.ISO_8859_1); }
            return s.endsWith("\r") ? s.substring(0, s.length() - 1) : s;
        }
    }

    private void part(String name, long from, long to, long time) {
        String n = name;
        for (int i = 2; find("/" + n) != null; i++) n = name + "." + i;
        Entry e = new Entry("");
        e.mode = Entry.S_IFREG | 0444;
        e.size = to - from;
        e.mtime = e.atime = e.ctime = time;
        add(n, e, () -> ArchiveFs.slice(file, from, to - from));
    }

    // ---- patches ----

    private static String target(String l) {
        String s = l.substring(4);
        int t = s.indexOf('\t');
        s = (t >= 0 ? s.substring(0, t) : s.replaceFirst("\\s+\\d{4}-\\d\\d-\\d\\d .*$", "")).strip();
        return s.length() > 1 && s.startsWith("\"") && s.endsWith("\"") ? s.substring(1, s.length() - 1) : s;
    }

    private void patch(Lines l) throws IOException {
        long time = origin.stat(true).mtime, from = 0;
        String name = null, old = null;
        boolean git = false, header = false;
        int minus = 0, plus = 0;                                  // lines left in the current hunk
        for (String s; (s = l.next()) != null; ) {
            if (minus > 0 || plus > 0) {
                char c = s.isEmpty() ? ' ' : s.charAt(0);
                if (c == '-') minus--; else if (c == '+') plus--; else if (c != '\\') { minus--; plus--; }
                continue;
            }
            Matcher h = HUNK.matcher(s);
            if (h.find()) { minus = h.group(1) == null ? 1 : Integer.parseInt(h.group(1)); plus = h.group(2) == null ? 1 : Integer.parseInt(h.group(2)); header = false; continue; }
            boolean start = s.startsWith("diff ") || s.startsWith("Index: ") || !header && (s.startsWith("--- ") || s.startsWith("*** ")) && !s.matches("(\\*\\*\\*|---) \\d+(,\\d+)? (\\*\\*\\*\\*|----)");
            if (start) {
                if (name != null) part(clean(name, git) + ".diff", from, l.start, time);
                if (name != null || !header) from = l.start;
                header = true; git = s.startsWith("diff --git ");
                name = old = null;
                if (git) { Matcher m = Pattern.compile("^diff --git a/.* b/(.*)$").matcher(s); if (m.find()) name = "b/" + m.group(1); }
                else if (s.startsWith("Index: ")) name = s.substring(7).strip();
                else if (s.startsWith("diff ")) name = s.substring(s.lastIndexOf(' ') + 1);
            }
            if (s.startsWith("--- ") && header && old == null || s.startsWith("*** ") && header && old == null) { old = target(s); if (name == null) name = old; }
            else if (header && old != null && (s.startsWith("+++ ") || s.startsWith("--- "))) { String t = target(s); name = t.equals("/dev/null") ? old : t; header = false; }
        }
        if (name != null) part(clean(name, git) + ".diff", from, l.next, time);
    }
    private static final Pattern HUNK = Pattern.compile("^@@ -\\d+(?:,(\\d+))? \\+\\d+(?:,(\\d+))? @@");

    private static String clean(String n, boolean git) { return git || n.startsWith("a/") || n.startsWith("b/") ? n.replaceFirst("^[ab]/", "") : n; }

    // ---- mailboxes ----

    private void mbox(Lines l) throws IOException {
        long from = -1, time = 0;
        int n = 0;
        String subject = "", folded = null;
        boolean head = false, blank = true;
        while (true) {
            String s = l.next();
            if (s == null || blank && s.startsWith("From ")) {
                if (from >= 0) part(String.format("%05d_%s", ++n, subject.isEmpty() ? "no subject" : subject), from, s == null ? l.next : l.start, time);
                if (s == null) return;
                from = l.start; head = true; subject = ""; time = 0; folded = null; blank = false;
                continue;
            }
            if (head) {
                if (folded != null && (s.startsWith(" ") || s.startsWith("\t"))) folded += " " + s.strip();
                else {
                    if (folded != null) { subject = subject(folded); folded = null; }
                    if (s.isEmpty()) head = false;
                    else if (s.regionMatches(true, 0, "Subject:", 0, 8)) folded = s.substring(8).strip();
                    else if (s.regionMatches(true, 0, "Date:", 0, 5)) time = date(s.substring(5).strip());
                }
            }
            blank = s.isEmpty();
        }
    }

    private static long date(String s) {
        try { return java.time.ZonedDateTime.parse(s.replaceFirst("\\s*\\(.*\\)$", "").replaceAll("\\s+", " "), java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli(); }
        catch (java.time.DateTimeException e) { return 0; }
    }

    /** Decodes =?charset?B?...?= words and removes what cannot be part of a file name. */
    static String subject(String s) {
        Matcher m = Pattern.compile("=\\?([^?*]+)(?:\\*[^?]*)?\\?([bBqQ])\\?([^?]*)\\?=(?:\\s+(?==\\?))?").matcher(s);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String r;
            try {
                byte[] d;
                if (m.group(2).equalsIgnoreCase("b")) d = Base64.getMimeDecoder().decode(m.group(3));
                else {
                    ByteArrayOutputStream o = new ByteArrayOutputStream();
                    String q = m.group(3);
                    for (int i = 0; i < q.length(); i++) { char c = q.charAt(i); if (c == '=' && i + 2 < q.length()) { o.write(Integer.parseInt(q.substring(i + 1, i + 3), 16)); i += 2; } else o.write(c == '_' ? ' ' : c); }
                    d = o.toByteArray();
                }
                r = new String(d, Charset.forName(m.group(1)));
            } catch (IllegalArgumentException e) { r = m.group(3); }
            m.appendReplacement(sb, Matcher.quoteReplacement(r));
        }
        String r = m.appendTail(sb).toString().replaceAll("[\\p{Cntrl}/\\\\:*?\"<>|]+", "_").strip();
        return r.length() > 100 ? r.substring(0, 100) : r;
    }

    // ---- ls -lR ----

    private void listing(Lines l) throws IOException {
        String dir = "", top = null;
        for (String s; (s = l.next()) != null; ) {
            if (s.isBlank() || s.startsWith("total ")) continue;
            Entry e = LsParser.parse(s);
            if (e == null) {
                if (!s.endsWith(":")) continue;
                dir = s.substring(0, s.length() - 1);
                if (top == null) top = dir;
                if (dir.equals(top)) dir = ""; else if (dir.startsWith(top.endsWith("/") ? top : top + "/")) dir = dir.substring(top.length()).replaceFirst("^/", "");
                continue;
            }
            if (e.name.equals(".") || e.name.equals("..")) continue;
            if (top == null) top = ".";
            String p = dir.isEmpty() ? e.name : dir + "/" + e.name;
            add(p, e, () -> {                                    // the real file usually lies next to the listing
                VPath v = origin.parent();
                for (String x : p.split("/")) v = v.child(x);
                return v.read();
            });
        }
    }

    @Override protected void writable() throws IOException { throw new IOException(type == Type.PATCH ? "The files of a patch are read-only" : "This is a read-only view"); }
    @Override public void close() { if (!origin.isLocal() || !file.equals(origin.file())) file.delete(); }
}
