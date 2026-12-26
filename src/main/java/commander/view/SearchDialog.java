package commander.view;

import commander.app.Mask;
import commander.tui.*;
import java.util.regex.*;

/** Search settings shared by viewer, editor and diff viewer. */
public final class SearchDialog {
    public String text = "", replace = "";
    public int type;
    public boolean caseSens, backwards, whole, inSelection, all;
    public Pattern pattern;
    public byte[] hex;

    /** Asks for the pattern. Returns 0 for search, 1 for "find all" and -1 if cancelled or invalid. */
    public int ask(boolean replacing, boolean allowHex, boolean allowAll) {
        Form f = new Form(replacing ? "Replace" : "Search", 62);
        Widgets.Input i = f.input("Enter search string:", "search", text);
        Widgets.Input r = replacing ? f.input("Enter replacement string:", "replace", replace) : null;
        f.line().columns();
        Widgets.Radio t = allowHex ? f.radio(type, "No&rmal", "Re&gular expression", "He&xadecimal", "Wildcard searc&h") : f.radio(type == 3 ? 2 : type == 2 ? 0 : type, "No&rmal", "Re&gular expression", "Wildcard searc&h");
        f.nextColumn();
        Widgets.Check cs = f.check("Case &sensitive", caseSens), bw = f.check("&Backwards", backwards);
        Widgets.Check se = replacing ? f.check("In se&lection", inSelection) : null;
        Widgets.Check wh = f.check("&Whole words", whole);
        f.endColumns();
        if (allowAll) f.buttons("&OK", "&Find all", "&Cancel"); else f.buttons("&OK", "&Cancel");
        int b = f.run();
        if (b < 0 || b == (allowAll ? 2 : 1) || i.get().isEmpty()) return -1;
        if (b == 1) commander.Config.addHistory("search", i.get());
        text = i.get();
        if (r != null) replace = r.get();
        type = allowHex ? t.sel : t.sel == 2 ? 3 : t.sel;
        caseSens = cs.on; backwards = bw.on; whole = wh.on; inSelection = se != null && se.on;
        return compile() ? b : -1;
    }

    public boolean compile() {
        hex = null;
        try {
            if (type == 2) { hex = parseHex(text); return true; }
            String p = type == 0 ? Pattern.quote(text) : type == 1 ? text : Mask.toRegex(text, true);
            if (whole) p = "(?<!\\w)(?:" + p + ")(?!\\w)";
            pattern = Pattern.compile(p, Pattern.MULTILINE | (caseSens ? 0 : Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE));
            return true;
        } catch (PatternSyntaxException e) { Msg.error("Invalid pattern: " + e.getDescription()); }
        catch (IllegalArgumentException e) { Msg.error(e.getMessage()); }
        return false;
    }

    /** Accepts hex digits, 0x prefixes and quoted strings: 0xff 00 "text". */
    static byte[] parseHex(String s) {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        Matcher m = Pattern.compile("\\s*(?:\"([^\"]*)\"|(?:0[xX])?([0-9a-fA-F]+))").matcher(s);
        int at = 0;
        while (at < s.length() && m.find(at) && m.start() == at) {
            if (m.group(1) != null) o.writeBytes(m.group(1).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            else { String h = m.group(2); if (h.length() % 2 == 1) h = "0" + h; for (int i = 0; i < h.length(); i += 2) o.write(Integer.parseInt(h.substring(i, i + 2), 16)); }
            at = m.end();
        }
        if (o.size() == 0 || !s.substring(at).isBlank()) throw new IllegalArgumentException("Invalid hexadecimal pattern");
        return o.toByteArray();
    }
}
