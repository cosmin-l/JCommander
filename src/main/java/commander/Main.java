package commander;

import commander.app.*;
import commander.edit.Editor;
import commander.tui.*;
import commander.vfs.*;
import commander.view.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Program entry: parses options, sets up the terminal and opens the requested view. */
public final class Main {
    private Main() {}
    public static final String NAME = "Commander", VERSION = "1.0.0";

    private static final String USAGE = """
        Usage: commander [options] [left directory] [right directory]
               commander -v file      view a file
               commander -e [file]    edit a file; file:123 or +123 file starts at a line
               commander -d a b       compare two files

        Options:
          -a, --ascii            draw lines with plain ASCII characters
          -b, --nocolor          use the monochrome skin
          -d, --nomouse          disable the mouse (without two file names)
          -S, --skin NAME        use a skin: slate, classic, light, mono, forest, highcontrast
          -u, --nosubshell       run every command in its own shell
          -U, --subshell         keep one persistent subshell (default)
          -P, --printwd FILE     write the last directory to FILE on exit
          -C, --config DIR       use another configuration directory
          -K, --keymap FILE      use another key map
          -l, --ftplog FILE      write the FTP dialog to FILE (without passwords)
          -F, --datadir-info     print the directories in use
          -V, --version          print the version
          -h, --help             print this text
        """;

    public static void main(String[] args) {
        String mode = "", skin = null, printwd = null;
        boolean ascii = false, mouse = true, info = false;
        List<String> files = new ArrayList<>();
        int line = 0;
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            switch (a) {
                case "-h", "--help" -> { System.out.print(USAGE); return; }
                case "-V", "--version" -> { System.out.println(NAME + " " + VERSION); return; }
                case "-a", "--ascii" -> ascii = true;
                case "-b", "--nocolor" -> skin = "mono";
                case "--nomouse" -> mouse = false;
                case "-d", "--diff" -> { mode = "diff"; }
                case "-v", "--view" -> mode = "view";
                case "-e", "--edit" -> mode = "edit";
                case "-u", "--nosubshell" -> Shell.usePty = false;
                case "-U", "--subshell" -> Shell.usePty = true;
                case "-F", "--datadir-info" -> info = true;
                case "-K", "--keymap", "-l", "--ftplog" -> {
                    if (++i >= args.length) { System.err.println(a + " needs a value"); System.exit(2); }
                    try {
                        if (a.startsWith("-K") || a.equals("--keymap")) { Keymap.file = Path.of(args[i]).toAbsolutePath(); if (!Files.isReadable(Keymap.file)) throw new IOException("no such file"); }
                        else FtpFs.log = new PrintWriter(new FileWriter(args[i], true), true);
                    } catch (IOException e) { System.err.println("Cannot open " + args[i] + ": " + e.getMessage()); System.exit(2); }
                }
                case "-S", "--skin", "-P", "--printwd", "-C", "--config" -> {
                    if (++i >= args.length) { System.err.println(a + " needs a value"); System.exit(2); }
                    if (a.equals("-S") || a.equals("--skin")) skin = args[i]; else if (a.startsWith("-P") || a.equals("--printwd")) printwd = args[i]; else Config.dir = Path.of(args[i]).toAbsolutePath();
                }
                default -> {
                    if (a.matches("\\+\\d+")) line = Integer.parseInt(a.substring(1));
                    else if (a.startsWith("-") && a.length() > 1 && !Files.exists(Path.of(a))) { System.err.println("Unknown option " + a + ". Try --help."); System.exit(2); }
                    else files.add(a);
                }
            }
        }
        if (info) { System.out.println("Configuration: " + Config.dir + "\nHome:          " + System.getProperty("user.home") + "\nTemporary:     " + System.getProperty("java.io.tmpdir") + "\nShell:         " + Shell.program()); return; }
        if (mode.equals("diff") && files.size() != 2) { mouse = false; mode = ""; }
        if (mode.equals("view") && files.isEmpty()) { System.err.println("No file to view"); System.exit(2); }

        Config.load();
        Skin.load(skin != null ? skin : Config.str("skin", "slate"));
        Keymap.load();
        Form.fileCompleter = Completer::path;
        Ui.scr.ascii = ascii || Config.flag("ascii", false);
        Term t;
        try { t = new Term(); }
        catch (IOException | RuntimeException | LinkageError e) {
            if (ConsoleWindow.wanted()) {
                System.out.println(NAME + " runs in its own console window.");
                try { System.exit(ConsoleWindow.run(Main.class.getName(), args)); } catch (RuntimeException | LinkageError x) { System.err.println(x.getMessage()); }
            }
            System.err.println(NAME + " needs an interactive terminal: " + e.getMessage()); System.exit(1); return; }
        t.mouse = mouse && Config.flag("mouse", true);
        Thread hook = new Thread(t::close);
        Runtime.getRuntime().addShutdownHook(hook);
        FileManager fm = null;
        String failure = null;
        try {
            Ui.init(t, Config.num("esc_timeout", 300));
            VPath cwd = VPath.local(System.getProperty("user.dir"));
            switch (mode) {
                case "view" -> { VPath f = VfsManager.resolve(cwd, files.get(0)); Viewer v = new Viewer(f, Source.open(f), false); if (line > 0) v.gotoLine(line); Ui.open(v); }
                case "edit" -> {
                    if (files.isEmpty()) Editor.open(null, 0);
                    // the first file ends up in front
                    for (int i = files.size() - 1; i >= 0; i--) {
                        VPath f;
                        int at = i == 0 ? line : 0;
                        String n = files.get(i);
                        if (!Files.exists(new File(n.replaceFirst(":\\d+$", "")).toPath()) || !n.matches(".*:\\d+")) f = VfsManager.resolve(cwd, n);
                        else { int c = n.lastIndexOf(':'); at = Integer.parseInt(n.substring(c + 1)); f = VfsManager.resolve(cwd, n.substring(0, c)); }
                        Editor.open(f, at);
                    }
                }
                case "diff" -> Ui.open(new DiffView(VfsManager.resolve(cwd, files.get(0)), VfsManager.resolve(cwd, files.get(1))));
                default -> {
                    VPath l = files.isEmpty() ? cwd : VfsManager.resolve(cwd, files.get(0)), r = cwd;
                    if (files.size() > 1) r = VfsManager.resolve(cwd, files.get(1));
                    else { String s = Config.ini.get("right", "dir", null); if (s != null && Files.isDirectory(Path.of(s))) r = VPath.local(s); }
                    fm = new FileManager(l, r);
                    Ui.open(fm);
                    if (Config.flag("auto_menu", false)) { FileManager m = fm; Ui.post(() -> m.action("Menu")); }
                }
            }
            Ui.mainLoop();
            if (fm != null && Config.flag("auto_save", true)) fm.saveSetup(); else { Config.save(); Config.saveHistory(); }
            if (fm != null && printwd != null) Files.writeString(Path.of(printwd), fm.lastDir());
        } catch (UncheckedIOException e) { failure = null; }          // the terminal went away
        catch (IOException | RuntimeException e) { failure = String.valueOf(e.getMessage()); }
        Shell.close();
        VfsManager.closeAll();
        t.close();
        try { Runtime.getRuntime().removeShutdownHook(hook); } catch (IllegalStateException ignored) { }
        if (failure != null) { System.err.println(NAME + ": " + failure); System.exit(1); }
        System.exit(0);
    }
}
