# Commander

A two-panel file manager for text terminals on Windows, Linux and macOS, written in Java. It works the way
Midnight Commander does, with panels, a viewer, an editor, file comparison, archives and remote file systems,
but it is an independent program and shares no code with it.

![Two panels with marked files](docs/screenshots/panels.png)

> Tested on Windows 11 and Ubuntu 24.04. macOS support is built in but has not been tested yet.

## Quick start

You need Java 21 or newer. Windows needs version 10 1809 or later.

    ./gradlew build
    java --enable-native-access=ALL-UNNAMED -jar build/commander.jar

`build` compiles the program, runs the tests and creates the self-contained `build/commander.jar`. The extra
option only hides a warning that newer Java versions print.

`./gradlew installDist` also creates start scripts in `build/install/commander/bin`. Add that directory to your
`PATH` to start the program with `commander`.

## Features

- **Panels:** full, brief, long and custom listings, directory tree, quick view, file details, sorting, filters,
  directory hotlist and history
- **File operations:** copy, move and delete with wildcard renaming, conflict handling, resuming and background jobs;
  permissions, owners, links and Windows attributes
- **Persistent shell:** variables and the current directory are kept between commands
- **Viewer:** text and hexadecimal modes, search, bookmarks, many encodings, files that are still growing
- **Editor:** syntax highlighting, several windows, column blocks, regular expressions, macros, undo and redo,
  paragraph formatting, spell checking, tags
- **File comparison:** side by side, with merging and editing
- **Find file:** by name and content, with results in a panel
- **Customization:** key map, color skins, user menus and file associations

## Screenshots

**Copying marked files**

![Copy dialog on top of the panels](docs/screenshots/copy.png)

**Editor with syntax highlighting and a second file in a window**

![Editor with two open files](docs/screenshots/editor-windows.png)

**Comparing two files**

![Side by side file comparison](docs/screenshots/diff.png)

**The `classic` skin**, one of six (`commander -S classic`)

![Panels in the classic blue skin](docs/screenshots/classic.png)

## Command line

    commander [options] [left directory] [right directory]
    commander -v FILE            view a file
    commander -e FILE:120        edit a file at line 120; several files open in windows
    commander -d OLD NEW         compare two files

| Option | Meaning |
| --- | --- |
| `-S`, `--skin NAME` | use a skin: slate, classic, light, mono, forest, highcontrast |
| `-a`, `--ascii` | draw lines with plain ASCII characters |
| `-b`, `--nocolor` | use the monochrome skin |
| `-d`, `--nomouse` | disable the mouse (when no two files are given) |
| `-u`, `--nosubshell` | run every command in its own shell |
| `-P`, `--printwd FILE` | write the last directory to FILE on exit |
| `-C`, `--config DIR` | use another configuration directory |
| `-K`, `--keymap FILE` | use another key map |
| `-l`, `--ftplog FILE` | log the FTP dialog, without passwords |
| `-F`, `--datadir-info` | print the directories in use |

`commander --help` prints the complete list.

To stay in the last directory after leaving, add this function to `~/.bashrc` or `~/.zshrc`:

    cmdr() { local f=$(mktemp); commander -P "$f" "$@"; cd "$(cat "$f")"; rm -f "$f"; }

## Main keys

| Key | Action | Key | Action |
| --- | --- | --- | --- |
| Tab | other panel | F1 | help |
| Enter | open | F2 | user menu |
| Insert | mark a file | F3 / F4 | view / edit |
| `+` `\` `*` | mark, unmark, invert | F5 / F6 | copy / move or rename |
| Ctrl-S | quick search | F7 / F8 | new directory / delete |
| Alt-? | find files | F9 | menu |
| Ctrl-\ | directory hotlist | F10 | quit |
| Ctrl-O | show the shell | Alt-Shift-E | recently used files |

If function keys do not reach the program, press Esc and then a digit: Esc 5 is F5, Esc 0 is F10.
The help (F1) describes all keys.

## Archives and remote files

Press Enter on an archive, or use `cd` with an address such as `cd sftp://user@host/dir`.

| Kind | Access |
| --- | --- |
| zip (jar, docx, ...), tar and compressed tar, 7z, cpio | read and write |
| `ftp://`, `ftps://`, `sftp://`, `sh://` | read and write |
| deb, rpm, ar, arj, iso, single compressed files | read |
| rar, cab, lzh, wim and others | read, if 7-Zip is installed |
| `.patch`, `.diff`, `.mbox`, `.ls-lR` | read |
| `gitfs://REVISION`, `dpkg://`, `rpms://` | read, needs git, dpkg or rpm |
| `undel://PARTITION` | read, deleted files of an ext2 file system; usually needs root rights |

SFTP and shell connections use the keys, known hosts and configuration in `~/.ssh`. FTP logins can be read
from `~/.netrc`.

## Shells

- **Windows:** `cmd.exe` is the default. Set `powershell.exe` or `pwsh.exe` in Options, Configuration.
- **Linux and macOS:** your login shell is used; bash, zsh, fish, ksh and dash are supported.

## Configuration

Settings are stored in `%APPDATA%\commander` on Windows and `~/.config/commander` elsewhere. The environment
variable `COMMANDER_HOME` or the option `-C` selects another directory.

| File | Contents |
| --- | --- |
| `commander.ini` | all options |
| `keymap.ini` | key bindings |
| `ext.ini` | programs for opening, viewing and editing files |
| `menu.unix`, `menu.windows`, `menu.editor` | user menus |
| `filehighlight.ini` | colors of file types |
| `syntax.conf` | syntax highlighting rules |
| `skins/NAME.ini` | color skins |
| `extfs.d/` | your own programs for more archive types |

The Command menu, and the Options menu of the editor, create and open most of these files for editing.

## Limitations

- S3 storage and writing rar archives are not supported.
- Undelete recovers contents but not file names. It rarely works on ext3 and ext4, or on ext2 file systems
  written by the ext4 driver of Linux.
- Spell checking needs aspell or hunspell.

## Development

On Windows, running `commander.Main` from IntelliJ IDEA or with `./gradlew run` opens a console window, because
the output window of the IDE is not a terminal. To debug, start the program in a terminal with
`-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=5005` and attach the debugger. On Linux and macOS
start it from a terminal.

    ./gradlew test               # tests only; includes local FTP and SFTP servers
    ./gradlew installDist        # start scripts

| Package | Contents |
| --- | --- |
| `commander.tui` | terminal access, key decoding, screen buffer, dialogs, menus |
| `commander.vfs` | local, archive, FTP and SSH file systems |
| `commander.app` | panels, file operations, find, user menu, options, shell |
| `commander.view` | viewer and file comparison |
| `commander.edit` | editor |

The default key map, skins, syntax rules, help and menus are plain text files in
`src/main/resources/commander`.

Libraries: JLine, pty4j, JNA, Commons Compress, XZ for Java, zstd-jni, JSch (mwiede fork) and Commons Net.
