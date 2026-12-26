package commander.app;

import commander.*;
import commander.tui.*;
import commander.vfs.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Settings and management dialogs. */
final class Options {
    private Options() {}

    static void configuration() {
        Form f = new Form("Configure options", 74);
        f.columns();
        f.option("&Use internal edit", "internal_edit", true);
        f.option("Use internal &view", "internal_view", true);
        f.option("&Compute totals", "compute_totals", true);
        f.option("Keep &partial files", "keep_partial", false);
        f.option("P&reserve attributes", "preserve", true);
        f.option("&Safe delete", "safe_delete", false);
        f.option("Mkdir auto&name", "auto_fill_mkdir", false);
        f.option("Safe over&write", "safe_overwrite", false);
        f.option("Chec&k free space first", "check_space", true);
        f.nextColumn();
        f.option("S&hell patterns", "shell_patterns", true);
        f.option("&Auto save setup", "auto_save", true);
        f.option("Terminal clip&board (OSC 52)", "osc52", true);
        f.option("View: remember p&osition", "save_position", true);
        f.option("View: open binaries in he&x", "view_auto_hex", false);
        f.option("Ask for the name of new files", "ask_new_file", false);
        f.option("Cd follows &links", "cd_follows_links", true);
        f.option("Open the &menu at start", "auto_menu", false);
        f.option("Pull menus &down at once", "drop_menus", false);
        f.endColumns().line("Shell");
        Widgets.Input sh = f.input("Shell program (empty for the system default):", null, Config.str("shell", ""));
        Widgets.Radio pause = f.radio(Config.str("pause_after_run", "never").equals("always") ? 1 : 0, "Return at once af&ter a command", "&Wait for a key after a command");
        Widgets.Input esc = f.field("Escape key timeout in ms:", "" + Config.num("esc_timeout", 300), 27);
        f.buttons("&OK", "&Cancel");
        if (!f.ok()) return;
        Config.set("shell", sh.get()); Config.set("pause_after_run", pause.sel == 1 ? "always" : "never");
        try { int n = Math.max(20, Math.min(3000, Integer.parseInt(esc.get().trim()))); Config.set("esc_timeout", n); Ui.escTimeout(n); } catch (NumberFormatException e) { Msg.error("Invalid number"); }
    }

    static void layout() {
        Form f = new Form("Layout", 60);
        f.columns().text("Panel split");
        Widgets.Radio r = f.radio(Config.flag("horizontal_split", false) ? 1 : 0, "&Vertical", "&Horizontal");
        Widgets.Input pc = f.field("First panel %:", "" + Config.num("split", 50), 15);
        f.nextColumn().text("Other");
        f.option("&Menubar visible", "menubar", true);
        f.option("Command &prompt", "command_prompt", true);
        f.option("&Keybar visible", "keybar", true);
        f.option("H&intbar visible", "hintbar", true);
        f.option("&Terminal window title", "xterm_title", true);
        f.option("&Free space display", "free_space", true);
        f.endColumns().buttons("&OK", "&Cancel");
        if (!f.ok()) return;
        Config.set("horizontal_split", r.sel == 1);
        try { Config.set("split", Math.max(10, Math.min(90, Integer.parseInt(pc.get().trim())))); } catch (NumberFormatException e) { Msg.error("Invalid number"); }
    }

    static void panels() {
        Form f = new Form("Panel options", 72);
        f.columns();
        f.option("Show &mini-status", "mini_status", true);
        f.option("Use SI si&ze units", "si_units", false);
        f.option("Mi&x all files", "mix_files", false);
        f.option("Show &backup files", "show_backup", true);
        f.option("Show &hidden files", "show_hidden", true);
        f.option("Mar&k moves down", "mark_moves_down", true);
        f.nextColumn();
        f.option("&Auto refresh", "auto_refresh", true);
        f.option("&Lynx-like motion", "lynx_motion", false);
        f.option("File &type colors", "highlight_files", true);
        f.option("&Case sens. quick search", "quick_search_case", false);
        f.option("&Invert also directories", "invert_dirs", false);
        f.option("Permission c&olors", "highlight_perms", false);
        f.option("C&enter the cursor", "center_scroll", false);
        f.endColumns().buttons("&OK", "&Cancel").ok();
    }

    static void confirmation() {
        Form f = new Form("Confirmation", 48);
        f.option("&Delete", "confirm_delete", true); f.option("O&verwrite", "confirm_overwrite", true); f.option("Recu&rsive delete", "confirm_recursive_delete", true);
        f.option("&Execute", "confirm_execute", false); f.option("E&xit", "confirm_exit", false); f.option("Directory &hotlist delete", "confirm_hotlist_delete", true);
        f.buttons("&OK", "&Cancel").ok();
    }

    static void skin() {
        List<String> l = Skin.available();
        String old = Skin.name;
        Form f = new Form("Appearance", 40);
        f.text("Skin:");
        Widgets.ListBox b = f.list(l, Math.max(0, l.indexOf(old)), Math.min(10, l.size()));
        b.moved = () -> { Skin.load(l.get(b.sel)); Ui.repaint(); };
        b.enter = () -> f.d.close(0);
        f.option("&Shadows", "shadows", true);
        f.buttons("&OK", "&Cancel");
        if (f.ok()) { Skin.load(l.get(b.sel)); Config.set("skin", Skin.name); } else Skin.load(old);
        Ui.repaint();
    }

    static void vfs() {
        Form f = new Form("Virtual file system", 66);
        Widgets.Input to = f.field("Close unused after seconds (0: never):", "" + Config.num("vfs_timeout", 600), 40);
        Widgets.Input ca = f.field("Keep FTP listings for seconds:", "" + Config.num("ftp_cache_seconds", 900), 40);
        Widgets.Input an = f.field("Anonymous FTP password:", Config.str("ftp_anonymous_password", "anonymous@"), 40);
        Widgets.Input en = f.field("FTP file name encoding:", Config.str("ftp_encoding", "UTF-8"), 40);
        f.option("&Passive mode for FTP", "ftp_passive", true);
        f.option("Use logins from ~/.&netrc", "ftp_netrc", true);
        f.option("Use an FTP pro&xy (host:port):", "ftp_use_proxy", false);
        Widgets.Input px = f.input("", "ftpproxy", Config.str("ftp_proxy", ""));
        Widgets.Input no = f.input("Hosts without proxy:", "ftpnoproxy", Config.str("ftp_no_proxy", "localhost 127.0.0.1"));
        f.text("SFTP and shell links use the keys, known hosts and configuration in ~/.ssh.");
        f.buttons("&OK", "&Cancel");
        if (!f.ok()) return;
        try {
            java.nio.charset.Charset.forName(en.get().trim());
            Config.set("vfs_timeout", Math.max(0, Integer.parseInt(to.get().trim())));
            Config.set("ftp_cache_seconds", Math.max(0, Integer.parseInt(ca.get().trim())));
            Config.set("ftp_encoding", en.get().trim());
        } catch (NumberFormatException e) { Msg.error("Invalid number"); }
        catch (IllegalArgumentException e) { Msg.error("Unknown encoding: " + en.get()); }
        Config.set("ftp_anonymous_password", an.get()); Config.set("ftp_proxy", px.get().trim()); Config.set("ftp_no_proxy", no.get().trim());
    }

    /** Shows pressed keys and binds them to actions. */
    static void learnKeys() {
        List<String> acts = new ArrayList<>();
        for (Map.Entry<String, Map<String, String>> s : Ini.parse(Ini.resource("keymap.ini")).sections.entrySet()) for (String a : s.getValue().keySet()) acts.add(s.getKey() + " / " + a);
        String[] last = {"none"};
        while (true) {
            Form f = new Form("Learn keys", 62);
            f.text("Choose an action, then press \"Define key\".");
            Widgets.ListBox l = f.list(acts, 0, Math.max(5, Math.min(14, Ui.scr.h - 12)));
            f.live(() -> {
                String[] p = acts.get(l.sel).split(" / ");
                return "Current key: " + (p[0].endsWith(":x") ? "C-x, then " : "") + Keymap.keysOf(p[0], p[1]) + "    Last key: " + last[0];
            });
            f.buttons("&Define key", "&Test a key", "&Close");
            int r = f.done().run();
            if (r != 0 && r != 1) return;
            Dialog d = new Dialog("Learn keys", 40, 3);
            d.add(new Widgets.Label(() -> "Press the key now"), 10, 1, 20);
            Key[] got = {null};
            d.keys = k -> { if (k.isMouse()) return true; got[0] = k; d.close(0); return true; };
            d.run();
            if (got[0] == null) continue;
            last[0] = got[0].name();
            if (r == 1) { Msg.info("Learn keys", "This key is called: " + last[0]); continue; }
            String[] p = acts.get(l.sel).split(" / ");
            Ini u = Ini.load(Config.file("keymap.ini"));
            u.put(p[0], p[1], Keymap.keysOf(p[0], p[1]).replace(last[0], "").trim() + " " + last[0]);
            try { u.save(Config.file("keymap.ini")); Keymap.load(); } catch (IOException e) { Msg.error(e.getMessage()); }
        }
    }

    static void sort(Panel p) {
        Form f = new Form("Sort order", 54);
        f.columns();
        Widgets.Radio r = f.radio(List.of(Panel.SORTS).indexOf(p.sort), "&Name", "&Version", "&Extension", "&Size", "&Modify time", "&Access time", "C&hange time", "&Inode", "&Unsorted");
        f.nextColumn();
        Widgets.Check x = f.check("Executable &first", p.execFirst), c = f.check("&Case sensitive", p.caseSens), v = f.check("&Reverse", p.reverse);
        f.endColumns().buttons("&OK", "Cance&l");
        if (!f.ok()) return;
        p.sort = Panel.SORTS[r.sel]; p.execFirst = x.on; p.caseSens = c.on; p.reverse = v.on;
        if (p.sort.equals("unsorted")) p.reload(); else p.sort();
    }

    static void format(Panel p) {
        String[] m = {"full", "brief", "long", "user"};
        Form f = new Form("Listing format", 66);
        Widgets.Radio r = f.radio(List.of(m).indexOf(p.mode), "&Full file list", "&Brief file list", "&Long file list", "&User defined:");
        Widgets.Input u = f.input("", "listformat", p.userFormat);
        Widgets.Input ms = f.input("User &mini status (empty: standard):".replace("&", ""), "ministatus", p.miniFormat);
        Widgets.Input n = f.field("Brief list columns:", "" + p.briefColumns, 21);
        f.text("Fields: type name size mtime atime ctime perm mode nlink inode owner group nuid ngid mark space |");
        f.buttons("&OK", "&Cancel");
        if (!f.ok()) return;
        if (!Panel.validFormat(u.get()) || !ms.get().isBlank() && !Panel.validFormat(ms.get())) { Msg.error("The user format contains an unknown field"); return; }
        p.kind = Panel.Kind.LISTING; p.mode = m[r.sel]; p.userFormat = u.get(); p.miniFormat = ms.get().trim();
        try { p.briefColumns = Math.max(1, Math.min(9, Integer.parseInt(n.get().trim()))); } catch (NumberFormatException ignored) { }
    }

    static void filter(Panel p) {
        Form f = new Form("Filter", 50);
        Widgets.Input i = f.input("Show only files that match:", "filter", p.filter);
        Widgets.Check fo = f.check("&Files only", p.filterFilesOnly), sh = f.check("&Using shell patterns", p.filterShell), cs = f.check("&Case sensitive", p.filterCase);
        f.buttons("&OK", "&Cancel");
        if (!f.ok()) return;
        try { Mask.compile(i.get().isEmpty() ? "*" : i.get(), sh.on || i.get().isEmpty(), cs.on); } catch (java.util.regex.PatternSyntaxException e) { Msg.error("Invalid pattern: " + e.getDescription()); return; }
        p.filter = i.get().equals("*") ? "" : i.get(); p.filterFilesOnly = fo.on; p.filterShell = sh.on; p.filterCase = cs.on;
        p.reload();
    }

    static VPath drive(VPath cur) {
        List<String> l = new ArrayList<>(), show = new ArrayList<>();
        if (Config.WINDOWS) for (File r : File.listRoots()) { l.add(r.getPath()); String n = ""; try { if (r.getTotalSpace() > 0) n = Files.getFileStore(r.toPath()).name(); } catch (IOException ignored) { } show.add(r.getPath() + "  " + n); }
        else {
            for (FileStore s : FileSystems.getDefault().getFileStores()) {
                String t = s.toString(), m = t.replaceFirst(" \\([^(]*\\)$", "");
                if (m.matches("/(proc|sys|dev|run|snap)(/.*)?") || l.contains(m)) continue;
                l.add(m); show.add(m + "  " + s.type());
            }
            if (!l.contains("/")) { l.add(0, "/"); show.add(0, "/"); }
        }
        l.add(System.getProperty("user.home")); show.add("Home directory");
        int sel = 0;
        for (int i = 0; i < l.size(); i++) if (cur.isLocal() && cur.nio().startsWith(l.get(i)) && l.get(i).length() >= l.get(sel).length()) sel = i;
        int i = Msg.pick("Choose a drive", show, sel);
        return i < 0 ? null : VPath.local(l.get(i));
    }

    static void vfsList(FileManager fm) {
        while (true) {
            List<String> l = VfsManager.active();
            Form f = new Form("Active VFS directories", 68);
            Widgets.ListBox b = f.list(new ArrayList<>(l), 0, 10);
            b.enter = () -> f.d.close(0);
            f.buttons("Change &to", "&Free VFSs now", "&Close");
            int r = f.done().run();
            if (r == 0 && b.sel < l.size()) { Vfs v = VfsManager.byName(l.get(b.sel)); if (v != null) fm.cdTo(new VPath(v, "/")); return; }
            if (r != 1) return;
            for (String n : l) {
                Vfs v = VfsManager.byName(n);
                boolean used = false;
                for (Panel p : fm.panels) for (VPath q = p.dir; q != null; q = q.fs().origin()) if (q.fs() == v) used = true;
                if (!used) VfsManager.free(n);
            }
        }
    }

    static void jobs() {
        while (true) {
            List<FileJob> l = new ArrayList<>(FileJob.jobs);
            List<String> s = new ArrayList<>();
            for (FileJob j : l) s.add(Screen.pad(j.state(), 9, false) + j.summary());
            Form f = new Form("Background jobs", 72);
            Widgets.ListBox b = f.list(s, 0, 8);
            f.buttons("Show &progress", "&Stop", "&Resume", "&Kill", "&Close");
            int[] n = {0};
            f.d.ticker = () -> { for (int i = 0; i < l.size(); i++) b.items.set(i, Screen.pad(l.get(i).state(), 9, false) + l.get(i).summary()); return ++n[0] % 5 == 0; };
            int r = f.done().run();
            if (r < 0 || r == 4) return;
            FileJob j = b.sel < l.size() ? l.get(b.sel) : null;
            if (j == null) return;
            switch (r) { case 0 -> { if (!j.finished) j.show(); return; } case 1 -> j.paused = true; case 2 -> j.paused = false; default -> j.abort(); }
        }
    }
}
