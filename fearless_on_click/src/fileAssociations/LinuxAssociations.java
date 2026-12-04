package fileAssociations;

import static fileAssociations.FileAssociations.baseName;
import static fileAssociations.FileAssociations.same;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.Stream;

import tools.Fs;
import utils.DistinctBy;
import utils.Join;
import utils.Push;
import utils.Streams;

public final class LinuxAssociations{
  public static Function<String,String> env= System::getenv;
  public static BiConsumer<List<String>,Function<String,RuntimeException>> run= LinuxAssociations::req;
  public static Consumer<List<String>> start= cmd -> Fs.of(() -> Fs.processBuilder(cmd).start());
  // No message reaches every program of a Linux desk that shows files: each program has its own entry, and the entries are the lines below.
  // The libraries of those programs read the types and the icon folders at most once in 5 seconds, so every entry is used again 6 seconds later.
  // An entry that only draws the icons again keeps what the person is doing; thumbnail-limit is such an entry.
  // show-hidden and show-backup-files load the folders again, needed when the type of a file changed; with thumbnail-limit sent just before, Caja does not read the types.
  // The file manager of elementary OS reads types and icons again when show-local-thumbnails changes.
  // Thunar draws again when its window icon goes back to the default one: the property must end on false.
  // Dolphin draws a file again only when the icon name of that file changed and the view is loaded again; dbus-send without --print-reply ends before Dolphin gets the call.
  // COSMIC Files reads types and icons once: only its desktop process, which the session starts again, can show a change. The kernel cuts the name of that process to 15 characters.
  // A file manager with no entry that loads folders again still reads one file again when the times of that file are set, also to the same times: the files of the desktop folder get that.
  // The desktop of Xfce 4.18 draws an icon again only then: its --reload draws the icons again from Xfce 4.20.
  // xdg-user-dir answers the home folder on a desk with no desktop folder: the files of the home folder are left alone.
  // An entry reads a preference, writes another value and writes the first value back: two scripts doing that at the same time would leave the other value, so each use of the entries holds a lock on the home folder, the same folder for every script of the person.
  // The script is started through systemd-run, which expands a dollar sign followed by an opening brace in its arguments: the script holds no such text.
  public static final String nudges= """
exec >/dev/null 2>&1 9<"$HOME"
bump(){ v=$(gsettings get "$1" thumbnail-limit | sed 's/.* //'); case "$v" in ''|*[!0-9]*) return 0;; esac; gsettings set "$1" thumbnail-limit $((v+1)); gsettings set "$1" thumbnail-limit "$v"; }
flip(){ v=$(gsettings get "$1" "$2"); case "$v" in true) o=false;; false) o=true;; *) return 0;; esac; gsettings set "$1" "$2" "$o"; gsettings set "$1" "$2" "$v"; }
nudge(){
  flock 9
  d=$(xdg-user-dir DESKTOP); case "$d" in ''|"$HOME"|"$HOME"/) d=$HOME/Desktop;; esac
  for f in "$d"/*; do if [ -f "$f" ]; then touch -r "$f" "$f"; fi; done
  if [ "$1" = reload ]; then flip org.gtk.gtk4.Settings.FileChooser show-hidden; flip org.mate.caja.preferences show-backup-files
  else bump org.gnome.nautilus.preferences; bump org.mate.caja.preferences; fi
  bump org.nemo.preferences; flip org.gnome.shell.extensions.ding check-x11wayland; flip io.elementary.files.preferences show-local-thumbnails
  if pgrep -x xfdesktop; then xfdesktop --reload; fi
  if pgrep -xi thunar; then
    p=/misc-change-window-icon; v=$(xfconf-query -c thunar -p $p)
    if [ "$v" = true ]; then xfconf-query -c thunar -p $p -s false; xfconf-query -c thunar -p $p -s true
    else xfconf-query -c thunar -p $p -n -t bool -s true; xfconf-query -c thunar -p $p -s false; [ -n "$v" ] || xfconf-query -c thunar -p $p -r; fi
  fi
  c=$XDG_CONFIG_HOME; [ -n "$c" ] || c=$HOME/.config; if [ -f "$c/lxqt/lxqt.conf" ]; then touch "$c/lxqt/lxqt.conf"; fi
  if pgrep -x plasmashell; then
    dbus-send --session --type=signal /KIconLoader org.kde.KIconLoader.iconChanged int32:0
    for f in "$d"/*; do dbus-send --session --type=signal /KDirNotify org.kde.KDirNotify.FilesChanged array:string:"desktop:/$(basename "$f")"; done
  fi
  for s in $(dbus-send --session --print-reply --dest=org.freedesktop.DBus /org/freedesktop/DBus org.freedesktop.DBus.ListNames | grep -o 'org[.]kde[.]dolphin-[0-9]*'); do
    for n in 1 2 3 4 5 6 7 8 9; do dbus-send --session --print-reply --dest=$s /dolphin/Dolphin_$n org.kde.KMainWindow.activateAction string:view_redisplay; done
  done
  flock -u 9
}
nudge "$1"; pkill -x cosmic-files-ap; sleep 6; nudge "$1"
""";
  private static final Map<String,Pattern> regexes= new ConcurrentHashMap<>();
  private static final Pattern declared= Pattern.compile("<mime-type type=[\"']([^\"']*)[\"']");
  record Glob(int weight, String type, String shown, boolean suffix){
    static Glob of(int weight, String type, String pattern, boolean cs){
      var shown= cs ? pattern : pattern.toLowerCase(Locale.ROOT);
      var suffix= shown.startsWith("*") && shown.chars().skip(1).noneMatch(c -> "*?[".indexOf(c) >= 0);
      return new Glob(weight, type, suffix ? shown.substring(1) : shown, suffix);
    }
    boolean matches(String name){ return suffix ? name.endsWith(shown) : regexes.computeIfAbsent(shown, Glob::regex).matcher(name).matches(); }
    private static Pattern regex(String shown){
      var regex= new StringBuilder();
      for (var c : shown.replace("[!", "[^").toCharArray()){ regex.append(wildcard(c)); }
      return Pattern.compile(regex.toString());
    }
    private static String wildcard(char c){
      return switch (c){
        case '*' -> ".*";
        case '?' -> ".";
        case '[', ']', '-', '^' -> String.valueOf(c);
        default -> Character.isLetterOrDigit(c) ? String.valueOf(c) : "\\"+c;
      };
    }
  }
  static void reconcile(String identity, String name, Predicate<String> belongsToFamily, Path command,
      List<Icon> extensions, List<String> existing, List<String> takenOver, Path programPng, Consumer<Path> replaced,
      Function<Map<String,String>,RuntimeException> notTaken,
      Function<String,RuntimeException> notWritable,
      Function<String,RuntimeException> halfDone){
    var types= takenOver.stream().map(e -> typeOf(identity, e)).collect(Collectors.toUnmodifiableSet());
    var chosen= choiceFiles().stream().filter(f -> lines(f).stream().anyMatch(l -> keyed(l, types))).toList();
    var untaken= new LinkedHashMap<String,List<String>>();
    takenOver.forEach(e -> untaken.put(e, chosen.stream().filter(f -> !Files.isWritable(f) && lines(f).stream().anyMatch(l -> keyed(l, Set.of(typeOf(identity, e))))).map(Path::toString).toList()));
    var globs= globs(belongsToFamily);
    extensions.stream().map(Icon::extension).filter(e -> weight(e, globs) > 100).forEach(e -> untaken.put(e, systemTypes(e, globs).toList()));
    FileAssociations.refuseUntaken(untaken, notTaken);
    var unwritable= registrations().stream().filter(f -> existing.contains(identityOf(f)))
      .flatMap(f -> Stream.of(f, f.getParent())).distinct().filter(f -> !Files.isWritable(f));
    var targets= (extensions.isEmpty() && existing.isEmpty()) ? Stream.<Path>of()
      : Stream.of(home("applications"), home("mime/packages"), iconDir("mimetypes"), iconDir("apps")).filter(d -> !writableForCreation(d));
    var refused= Stream.concat(unwritable, targets).map(Path::toString).toList();
    if (!refused.isEmpty()){ throw notWritable.apply(Join.of(refused, "", "\n", "")); }
    chosen.forEach(f -> Fs.ofV(() -> Files.writeString(f, Join.of(lines(f).stream().filter(l -> !keyed(l, types)), "", "\n", "\n", ""))));
    var wanted= extensions.isEmpty() ? Map.<Path,byte[]>of() : wanted(identity, name, command, extensions, programPng, globs);
    var mine= owned(identity::equals);
    if (mine.stream().allMatch(Files::exists) && same(existing, identity, mine, wanted)){ if (!wanted.isEmpty()){ rebuild(List.of(), halfDone); } return; }
    var reload= !takenOver.isEmpty() || !Set.copyOf(declared(identity)).equals(extensions.stream().map(Icon::extension).collect(Collectors.toUnmodifiableSet()));
    existing.forEach(s -> commandOf(s).filter(c -> !c.equals(command)).ifPresent(replaced));
    var gone= owned(Push.of(existing, identity)::contains);
    gone.stream().filter(f -> !wanted.containsKey(f)).forEach(f -> Fs.ofV(() -> Files.delete(f)));
    wanted.keySet().forEach(f -> Fs.ofV(() -> Files.createDirectories(f.getParent())));
    // A program built on Qt 5 that finds a package file in a folder of types with no mime.cache reads the package file itself, and never reads that file again: the folder gets its mime.cache before its first package file.
    if (!wanted.isEmpty() && !Files.exists(home("mime/mime.cache"))){ run.accept(List.of("update-mime-database", home("mime").toString()), halfDone); }
    var images= new IdentityHashMap<byte[],Path>();
    wanted.forEach((f,bytes) -> Fs.ofV(() -> written(f, bytes, images.putIfAbsent(bytes, f))));
    rebuild(gone, halfDone);
    told(reload);
  }
  private static void told(boolean reload){
    // A running program of the desk reads the icons of a theme again only when the time of the top folder of that theme changes, and compares that time in whole seconds.
    var theme= home("icons/hicolor");
    if (Files.isDirectory(theme)){ Fs.ofV(() -> Files.setLastModifiedTime(theme, FileTime.fromMillis(Math.max(System.currentTimeMillis(), Files.getLastModifiedTime(theme).toMillis() + 1000)))); }
    start.accept(List.of("sh", "-c", nudges, "sh", reload ? "reload" : "redraw"));
  }
  // A file that already holds what is wanted stays: a running program of the desk never finds the icon of the current type missing.
  private static void written(Path file, byte[] bytes, Path image) throws IOException{
    var kept= image == null
      ? Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Arrays.equals(Files.readAllBytes(file), bytes)
      : Files.isSymbolicLink(file) && Files.readSymbolicLink(file).equals(image.getFileName());
    if (kept){ return; }
    Files.deleteIfExists(file);
    if (image == null){ Files.write(file, bytes); return; }
    Files.createSymbolicLink(file, image.getFileName());
  }
  static void eradicateAll(Predicate<String> belongsToFamily, Function<String,RuntimeException> halfDone){
    var existing= existingIdentities(belongsToFamily);
    var gone= owned(belongsToFamily);
    gone.forEach(f -> Fs.ofV(() -> Files.delete(f)));
    if (existing.isEmpty()){ return; }
    rebuild(gone, halfDone);
    told(true);
  }
  static Map<String,String> holders(List<String> extensions){
    var database= globs(_ -> false);
    var parents= mimeDirs().stream().flatMap(d -> fields(d.resolve("subclasses"), " ")).collect(Collectors.groupingBy(p -> p.get(0), Collectors.mapping(p -> p.get(1), Collectors.toList())));
    var installed= desktops().map(f -> f.getFileName().toString()).collect(Collectors.toUnmodifiableSet());
    var choices= entries();
    var listing= new HashMap<String,List<String>>();
    desktops().gather(DistinctBy.of(Path::getFileName)).forEach(f -> opens(f).distinct().forEach(t -> listing.computeIfAbsent(t, _ -> new ArrayList<>()).add(f.getFileName().toString())));
    var res= new LinkedHashMap<String,String>();
    for (var e : extensions){
      var types= database.stream().filter(g -> g.matches("x"+e)).max(Comparator.comparingInt(Glob::weight)).map(Glob::type).stream().collect(Collectors.toCollection(ArrayList::new));
      for (var i= 0; i<types.size(); i++){ parents.getOrDefault(types.get(i), List.of()).stream().filter(p -> !types.contains(p)).forEach(types::add); }
      types.stream().flatMap(t -> holderOf(t, installed, choices, listing).stream()).findFirst().ifPresent(h -> res.put(e, h));
    }
    return res;
  }
  private static Optional<String> holderOf(String type, Set<String> installed, Map<String,Map<String,List<String>>> choices, Map<String,List<String>> listing){
    Function<String,List<String>> in= section -> choices.getOrDefault(section, Map.of()).getOrDefault(type, List.of());
    var removed= in.apply("[Removed Associations]");
    return Stream.concat(in.apply("[Default Applications]").stream(), Stream.concat(in.apply("[Added Associations]").stream(), listing.getOrDefault(type, List.of()).stream()).filter(n -> !removed.contains(n)))
      .filter(installed::contains).findFirst().map(n -> n.replaceFirst("\\.desktop$", ""));
  }
  private static Map<String,Map<String,List<String>>> entries(){
    var res= new HashMap<String,Map<String,List<String>>>();
    for (var list : choiceFiles()){
      var here= "";
      for (var l : lines(list).stream().map(String::strip).toList()){
        if (l.startsWith("[")){ here = l; continue; }
        var eq= l.indexOf('=');
        if (eq <= 0){ continue; }
        var types= res.computeIfAbsent(here, _ -> new HashMap<>()).computeIfAbsent(l.substring(0, eq).strip(), _ -> new ArrayList<>());
        split(l.substring(eq + 1)).forEach(types::add);
      }
    }
    return res;
  }
  private static boolean keyed(String line, Set<String> types){
    var eq= line.indexOf('=');
    return eq>0 && types.contains(line.substring(0, eq).strip());
  }
  private static Stream<Path> desktops(){ return appDirs().stream().flatMap(d -> listed(d, ".desktop").stream()); }
  private static final Pattern globbed= Pattern.compile("<glob pattern=\"\\*([^\"]*)\"");
  static List<String> declared(String identity){
    return lines(home("mime/packages").resolve(identity+".xml")).stream().map(globbed::matcher).filter(Matcher::find).map(m -> m.group(1)).toList();
  }
  static Optional<Path> commandOf(String identity){
    return desktops().filter(f -> baseName(f).equals(identity)).findFirst()
      .flatMap(f -> lines(f).stream().filter(l -> l.startsWith("TryExec=")).findFirst())
      .map(l -> Path.of(l.substring("TryExec=".length()).replace("\\\\", "\\")));
  }
  private static List<Path> registrations(){
    return Stream.concat(desktops(), mimeDirs().stream().flatMap(d -> listed(d.resolve("packages"), ".xml").stream())).toList();
  }
  static List<String> existingIdentities(Predicate<String> belongsToFamily){
    return registrations().stream().map(LinuxAssociations::identityOf).filter(belongsToFamily).distinct().sorted().toList();
  }
  private static List<Path> owned(Predicate<String> owner){
    var icons= icons().stream().filter(f -> baseName(f).matches(".+-[0-9a-f]+") && owner.test(identityOf(f)));
    var named= listed(iconDir("apps"), ".png").stream().filter(f -> owner.test(baseName(f)));
    var registered= registrations().stream().filter(f -> owner.test(identityOf(f)));
    return Streams.of(icons, named, registered).toList();
  }
  private static List<Glob> globs(Predicate<String> belongsToFamily){
    var res= new ArrayList<Glob>();
    var cleared= new HashSet<String>();
    for (var dir : mimeDirs()){
      var keep= keep(dir, belongsToFamily);
      var here= fields(dir.resolve("globs2"), ":").filter(f -> f.size()>2 && keep.test(f.get(1)) && !cleared.contains(f.get(1))).toList();
      here.stream().filter(f -> !f.get(2).equals("__NOGLOBS__"))
        .forEach(f -> res.add(Glob.of(Integer.parseInt(f.get(0)), f.get(1), f.get(2), f.size()>3 && List.of(f.get(3).split(",")).contains("cs"))));
      here.stream().filter(f -> f.get(2).equals("__NOGLOBS__")).forEach(f -> cleared.add(f.get(1)));
    }
    return List.copyOf(res);
  }
  private static Predicate<String> keep(Path dir, Predicate<String> belongsToFamily){
    var packages= listed(dir.resolve("packages"), ".xml").stream().collect(Collectors.partitioningBy(f -> belongsToFamily.test(baseName(f))));
    var family= packages.get(true).stream().flatMap(f -> lines(f).stream())
      .map(declared::matcher).filter(Matcher::find).map(m -> m.group(1)).collect(Collectors.toUnmodifiableSet());
    if (!dir.equals(home("mime"))){ return t -> !family.contains(t); }
    var others= Join.of(packages.get(false).stream().flatMap(f -> lines(f).stream()), "", "\n", "", "");
    return t -> !family.contains(t) && (others.contains("\""+t+"\"") || others.contains("'"+t+"'"));
  }
  private static Stream<List<String>> fields(Path file, String separator){
    return lines(file).stream().filter(l -> !l.isBlank() && !l.startsWith("#")).map(l -> List.of(l.strip().split(separator)));
  }
  private static Stream<String> opens(Path desktopFile){
    return lines(desktopFile).stream().filter(l -> l.startsWith("MimeType=")).findFirst().stream().flatMap(l -> split(l.substring("MimeType=".length())));
  }
  static boolean writableForCreation(Path dir){
    return Stream.iterate(dir, Objects::nonNull, Path::getParent).filter(Files::exists).findFirst().filter(Files::isWritable).isPresent();
  }
  private static Map<Path,byte[]> wanted(String identity, String name, Path command, List<Icon> extensions, Path programPng, List<Glob> globs){
    var res= new LinkedHashMap<Path,byte[]>();
    var body= new StringBuilder();
    var images= new HashMap<Path,byte[]>();
    var kept= icons().stream().map(FileAssociations::baseName).toList();
    for (var icon : extensions){
      var bytes= images.computeIfAbsent(icon.png(), Ico::png);
      var prefix= identity+"-"+HexFormat.of().formatHex(utf8(icon.extension()));
      var current= prefix+"%16s".formatted(hash(bytes)).replace(' ', '0');
      Stream.concat(Stream.of(current), kept.stream().filter(n -> n.startsWith(prefix) && n.substring(prefix.length()).matches("[0-9a-f]{16}")))
        .forEach(n -> res.put(iconDir("mimetypes").resolve(n+".png"), bytes));
      body.append(mimeType(identity, icon.extension(), current, globs));
    }
    var types= extensions.stream().map(i -> typeOf(identity, i.extension())).toList();
    res.put(home("applications").resolve(identity+".desktop"), utf8(desktopEntry(identity, name, command.toString(), windowClass(System.getProperty("sun.java.command")), types)));
    res.put(home("mime/packages").resolve(identity+".xml"), utf8("""
<?xml version="1.0" encoding="UTF-8"?>
<mime-info xmlns="http://www.freedesktop.org/standards/shared-mime-info">
%s</mime-info>
""".formatted(body)));
    res.put(iconDir("apps").resolve(identity+".png"), Ico.png(programPng));
    return Collections.unmodifiableMap(res);
  }
  private static void rebuild(List<Path> gone, Function<String,RuntimeException> halfDone){
    mimeDirs().stream().filter(d -> d.equals(home("mime")) || gone.stream().anyMatch(f -> f.getParent().equals(d.resolve("packages"))))
      .forEach(d -> run.accept(List.of("update-mime-database", d.toString()), halfDone));
    appDirs().stream().filter(d -> d.equals(home("applications")) || gone.stream().anyMatch(f -> f.getParent().equals(d)))
      .forEach(d -> run.accept(List.of("update-desktop-database", d.toString()), halfDone));
    tidy();
  }
  private static final List<String> generated= List.of("aliases", "generic-icons", "globs", "globs2", "icons", "magic", "mime.cache", "subclasses", "treemagic", "types", "version", "XMLnamespaces");
  // The files that the two database tools write for a folder with no package file and no .desktop file say nothing: they go, and so do the folders of types, icons and programs once empty.
  private static void tidy(){
    var mime= home("mime");
    if (entries(mime.resolve("packages")).isEmpty()){ generated.forEach(n -> Fs.ofV(() -> Files.deleteIfExists(mime.resolve(n)))); }
    if (listed(home("applications"), ".desktop").isEmpty()){ Fs.ofV(() -> Files.deleteIfExists(home("applications").resolve("mimeinfo.cache"))); }
    Stream.concat(entries(mime).stream(), Stream.of(mime, iconDir("mimetypes"), iconDir("apps"), home("icons/hicolor/256x256"), home("icons/hicolor"), home("icons"), home("applications"))).forEach(LinuxAssociations::emptied);
  }
  private static void emptied(Path dir){
    if (Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS) && entries(dir).isEmpty()){ Fs.ofV(() -> Files.delete(dir)); }
  }
  private static List<Path> entries(Path dir){
    if (!Files.isDirectory(dir)){ return List.of(); }
    return Fs.of(() -> { try (var s= Files.list(dir)){ return s.toList(); } });
  }
  private static Path home(String folder){ return dataHome().resolve(folder); }
  private static Path iconDir(String kind){ return home("icons/hicolor/256x256").resolve(kind); }
  public static String typeOf(String identity, String ext){ return ("application/x-"+identity+"-"+ext.substring(1)).toLowerCase(Locale.ROOT); }
  private static Stream<String> systemTypes(String ext, List<Glob> globs){ return globs.stream().filter(g -> g.matches("*"+ext)).map(Glob::type).distinct(); }
  // The desk gives a file the type whose glob has the highest weight: one above every other type of the extension makes the type of identity win, and leaves room for the next program that takes the extension.
  private static int weight(String ext, List<Glob> globs){ return 1 + globs.stream().filter(g -> g.matches("*"+ext)).mapToInt(Glob::weight).max().orElse(49); }
  private static byte[] utf8(String text){ return text.getBytes(StandardCharsets.UTF_8); }
  public static String hash(byte[] bytes){
    var h= 0xcbf29ce484222325L;
    for (var b : bytes){ h = (h ^ (b & 0xff)) * 0x100000001b3L; }
    return Long.toHexString(h);
  }
  // A type with no generic-icon has the generic icon "application-x-generic": a desk that asks its themes one by one for the two icons shows the generic icon of its own theme, and never the icon of the type, which is in the theme hicolor.
  private static String mimeType(String identity, String ext, String icon, List<Glob> globs){
    var subclass= Join.of(systemTypes(ext, globs).map(t -> "<sub-class-of type=\"%s\"/>".formatted(t)), "", "", "", "");
    return ("  <mime-type type=\"%s\">"
      +"<glob pattern=\"*%s\" weight=\"%s\"/>%s<icon name=\"%s\"/><generic-icon name=\"%s\"/></mime-type>\n")
      .formatted(typeOf(identity, ext), ext, weight(ext, globs), subclass, icon, icon);
  }
  public static String desktopEntry(String identity, String name, String command, String windowClass, List<String> types){
    return """
[Desktop Entry]
Type=Application
Name=%s
Exec=env LC_ALL=C.UTF-8 %s %%f
TryExec=%s
Icon=%s
StartupWMClass=%s
Terminal=false
MimeType=%s;
""".formatted(name, execArg(command), command.replace("\\", "\\\\"), identity, windowClass, Join.of(types, "", ";", ""));
  }
  private static String execArg(String s){
    return ("\""+s.replaceAll("[\"`$\\\\]", "\\\\$0")+"\"").replace("%", "%%").replace("\\", "\\\\");
  }
  public static String windowClass(String javaCommand){
    var main= javaCommand.split(" ")[0];
    return main.substring(main.indexOf('/') + 1).replace('.', '-');
  }
  private static List<Path> mimeDirs(){ return Push.of(dataHome(), dataDirs()).stream().map(d -> d.resolve("mime")).toList(); }
  private static Stream<String> split(String types){ return Stream.of(types.split(";")).map(String::strip).filter(s -> !s.isEmpty()); }
  // An icon of an extension can be a symbolic link whose image is gone: such a link is still an icon file of its identity.
  private static List<Path> icons(){ return entries(iconDir("mimetypes")).stream().filter(f -> f.getFileName().toString().endsWith(".png") && !Files.isDirectory(f)).sorted().toList(); }
  private static List<Path> listed(Path dir, String suffix){
    if (!Files.isDirectory(dir)){ return List.of(); }
    return Fs.of(() -> { try (var s= Files.list(dir)){ return s.filter(p -> p.getFileName().toString().endsWith(suffix) && Files.isRegularFile(p)).sorted().toList(); } });
  }
  // The desktop tools refuse a file that is not UTF-8 as a whole, so such a file declares nothing
  private static List<String> lines(Path file){
    if (!Files.isRegularFile(file)){ return List.of(); }
    try{ return Files.readAllLines(file); }
    catch (MalformedInputException _){ return List.of(); }
    catch (IOException e){ throw new UncheckedIOException(e); }
  }
  private static String identityOf(Path file){ return baseName(file).replaceFirst("-[0-9a-f]+$", ""); }
  static Path dataHome(){ return dir("XDG_DATA_HOME", userHome().resolve(".local").resolve("share")); }
  private static Path configHome(){ return dir("XDG_CONFIG_HOME", userHome().resolve(".config")); }
  private static Path userHome(){ return Path.of(System.getProperty("user.home")); }
  private static List<Path> dataDirs(){ return dirs("XDG_DATA_DIRS", List.of(Path.of("/usr/local/share"), Path.of("/usr/share"))); }
  private static List<Path> configDirs(){ return dirs("XDG_CONFIG_DIRS", List.of(Path.of("/etc/xdg"))); }
  //Every applications folder the desktop reads, nearest first.
  private static List<Path> appDirs(){ return Push.of(dataHome(), dataDirs()).stream().map(d -> d.resolve("applications")).toList(); }
  //The desktop reads a prefixed list before the plain one, one prefix per name in XDG_CURRENT_DESKTOP.
  private static List<String> listNames(){
    var prefixed= Stream.of(Objects.requireNonNullElse(env.apply("XDG_CURRENT_DESKTOP"), "").split(":"))
      .filter(de -> !de.isEmpty()).map(de -> de.toLowerCase(Locale.ROOT)+"-mimeapps.list").toList();
    return Push.of(prefixed, "mimeapps.list");
  }
  //Every place a chosen answer can live, in the order the desktop consults them.
  private static List<Path> choiceFiles(){
    return Stream.of(List.of(configHome()), configDirs(), appDirs()).flatMap(List::stream)
      .flatMap(root -> listNames().stream().map(root::resolve)).toList();
  }
  private static Path dir(String name, Path fallback){
    var v= env.apply(name);
    if (v==null || v.isBlank()){ return fallback; }
    var res= Path.of(v);
    return res.isAbsolute() ? res.normalize() : fallback;
  }
  private static List<Path> dirs(String name, List<Path> fallback){
    var v= env.apply(name);
    if (v==null || v.isBlank()){ return fallback; }
    var res= Stream.of(v.split(":")).filter(part -> !part.isBlank()).map(Path::of).filter(Path::isAbsolute).map(Path::normalize).toList();
    return res.isEmpty() ? fallback : res;
  }
  public static void cached(Path dir){
    if (!Files.isDirectory(dir)){ return; }
    var byType= new TreeMap<String,List<String>>();
    listed(dir, ".desktop").forEach(f -> opens(f).distinct().forEach(t -> byType.computeIfAbsent(t, _ -> new ArrayList<>()).add(f.getFileName().toString())));
    var text= byType.entrySet().stream().map(e -> e.getKey()+"="+String.join(";", e.getValue())+";\n").collect(Collectors.joining("", "[MIME Cache]\n", ""));
    Fs.ofV(() -> Files.writeString(dir.resolve("mimeinfo.cache"), text));
  }
  static void req(List<String> cmd, Function<String,RuntimeException> stepFailed){
    // A desk can lack update-desktop-database (KDE on Debian 12). The programs built on GLib find the program of a type only in the file that this tool writes.
    var missing= cmd.getFirst().equals("update-desktop-database") && Stream.of(System.getenv("PATH").split(":")).noneMatch(d -> Files.isExecutable(Path.of(d, cmd.getFirst())));
    if (missing){ cached(Path.of(cmd.get(1))); return; }
    var shown= Join.of(cmd, "", " ", "")+"\n";
    Process p;
    try{ p= Fs.processBuilder(cmd).redirectErrorStream(true).start(); }
    catch (IOException _){ throw stepFailed.apply(shown+"The program could not be started."); }
    var out= Fs.of(() -> new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
    if (p.onExit().join().exitValue() != 0){ throw stepFailed.apply((shown+out).strip()); }
  }
}
