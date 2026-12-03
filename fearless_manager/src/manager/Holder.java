package manager;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BOOLEAN;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.nio.charset.StandardCharsets.UTF_16LE;
import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.MalformedInputException;
import java.nio.file.AccessDeniedException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.stream.Stream;

import tools.Fs;
import utils.Push;

/// (extension->program) in os.holders: the desk starts program when a person opens a file with that extension.
/// The rules of each desk, and what a reconcile writes there, are in fileAssociations.FileAssociations of fearless_on_click.
final class Holder{
  static boolean holds(Path program, String extension){
    Fs.ensureDir(sharedFolder());
    while (true){
      var res= locked(() -> unlocked(program, extension));
      if (res.isPresent()){ return res.get(); }
    }
  }
  private static boolean unlocked(Path program, String extension){
    if (Fs.isWindows()){ return windows(program, extension); }
    if (Fs.isMac()){ return mac(program, extension); }
    return linux(program, extension, System::getenv);
  }
  static Path sharedFolder(){
    var home= Path.of(System.getProperty("user.home"));
    if (Fs.isWindows()){ return Path.of(System.getenv("LOCALAPPDATA")); }
    if (Fs.isMac()){ return home.resolve("Library").resolve("Application Support"); }
    return xdg(System::getenv, "XDG_DATA_HOME", "\n", home.resolve(".local").resolve("share").toString()).getFirst();
  }
  /// The lock of fearlessAssociations.lock, as a reconcile of fearless_on_click takes it: no reconcile changes the desk during the read.
  /// The file holds the process that holds the lock; empty when another process deleted the file after this channel was opened.
  /// The content is read through a second channel that stays open to the end: on Linux and macOS closing any channel of a file releases the locks of this process on that file.
  /// On Windows a deleted file keeps its name until every channel on it is closed, and until then opening that name is denied.
  static Optional<Boolean> locked(BooleanSupplier body){
    var file= sharedFolder().resolve("fearlessAssociations.lock");
    var mine= String.valueOf(ProcessHandle.current().pid()).getBytes(UTF_8);
    try (var ch= FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE)){
      ch.lock(Long.MAX_VALUE - 1, 1, false);
      ch.truncate(0);
      ch.write(ByteBuffer.wrap(mine), 0);
      try (var named= FileChannel.open(file, StandardOpenOption.READ)){
        var content= ByteBuffer.allocate(mine.length + 1);
        named.read(content, 0);
        if (!Arrays.equals(Arrays.copyOf(content.array(), content.position()), mine)){ return Optional.empty(); }
        try{ return Optional.of(body.getAsBoolean()); }
        finally{ Files.delete(file); }
      }
    }
    catch (NoSuchFileException _){ return Optional.empty(); }
    catch (AccessDeniedException e){
      if (!Files.isWritable(sharedFolder()) || Files.exists(file) && !Files.isWritable(file)){ throw new UncheckedIOException(e); }
      return Optional.empty();
    }
    catch (IOException e){ throw new UncheckedIOException(e); }
  }
  @SuppressWarnings("restricted")
  private static Object call(String library, String function, MemoryLayout result, Object... args){
    var layouts= Stream.of(args).map(a -> a instanceof Integer ? JAVA_INT : a instanceof Long ? ValueLayout.JAVA_LONG : a instanceof Boolean ? JAVA_BOOLEAN : ADDRESS).toArray(MemoryLayout[]::new);
    var symbol= SymbolLookup.libraryLookup(library, Arena.global()).find(function).orElseThrow();
    try{ return Linker.nativeLinker().downcallHandle(symbol, FunctionDescriptor.of(result, layouts)).invokeWithArguments(args); }
    catch (Throwable t){ throw new Error(t); }
  }
  /// A text value of the registry; the buffer holds the longest path of Windows inside an open command.
  private static Optional<String> registry(int root, String key, String name){
    var data= Arena.ofAuto().allocate(1 << 17);
    var size= Arena.ofAuto().allocateFrom(JAVA_INT, 1 << 17);
    var onlyText= 2;
    var status= (int)call("advapi32.dll", "RegGetValueW", JAVA_INT, MemorySegment.ofAddress(root), Arena.ofAuto().allocateFrom(key, UTF_16LE), Arena.ofAuto().allocateFrom(name, UTF_16LE), onlyText, MemorySegment.NULL, data, size);
    return status == 0 ? Optional.of(data.getString(0, UTF_16LE)) : Optional.empty();
  }
  private static boolean windows(Path program, String extension){
    var classes= 0x80000000;
    var user= 0x80000001;
    var choices= "Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\FileExts\\"+extension;
    var progId= registry(user, choices+"\\UserChoiceLatest\\ProgId", "ProgId").or(() -> registry(user, choices+"\\UserChoice", "ProgId")).or(() -> registry(classes, extension, "").filter(p -> !p.isEmpty()));
    return progId.flatMap(p -> registry(classes, p+"\\shell\\open\\command", "")).equals(Optional.of("\""+program+"\" \"%1\""));
  }
  private static boolean mac(Path program, String extension){
    var appKit= "/System/Library/Frameworks/AppKit.framework/AppKit";
    Function<String,Object> text= s -> call(appKit, "CFStringCreateWithCString", ADDRESS, MemorySegment.NULL, Arena.ofAuto().allocateFrom(s), 0x08000100);
    var type= call(appKit, "UTTypeCreatePreferredIdentifierForTag", ADDRESS, text.apply("public.filename-extension"), text.apply(extension.substring(1)), MemorySegment.NULL);
    var url= (MemorySegment)call(appKit, "LSCopyDefaultApplicationURLForContentType", ADDRESS, type, -1, MemorySegment.NULL);
    if (url.equals(MemorySegment.NULL)){ return false; }
    var buffer= Arena.ofAuto().allocate(4096);
    var located= (boolean)call(appKit, "CFURLGetFileSystemRepresentation", JAVA_BOOLEAN, url, true, buffer, 4096L);
    assert located;
    var bundle= Path.of(buffer.getString(0));
    var script= bundle.resolve("Contents").resolve("MacOS").resolve(bundle.getFileName().toString().replaceFirst("\\.app$", ""));
    var written= ("#!/bin/sh\nexec '"+program.toString().replace("'", "'\\''")+"' FearlessCommandOpened\n").getBytes(UTF_8);
    return Files.isRegularFile(script) && Arrays.equals(Fs.of(() -> Files.readAllBytes(script)), written);
  }
  private static List<Path> xdg(Function<String,String> env, String name, String separator, String fallback){
    var set= Stream.of(Objects.requireNonNullElse(env.apply(name), "").split(separator)).filter(s -> !s.isBlank()).map(Path::of).filter(Path::isAbsolute).map(Path::normalize).toList();
    return set.isEmpty() ? Stream.of(fallback.split(separator)).map(Path::of).toList() : set;
  }
  // The desktop tools refuse a file that is not UTF-8 as a whole, so such a file declares nothing
  private static List<String> lines(Path file){
    try{ return Files.isRegularFile(file) ? Files.readAllLines(file) : List.of(); }
    catch (MalformedInputException _){ return List.of(); }
    catch (IOException e){ throw new UncheckedIOException(e); }
  }
  private static Stream<List<String>> fields(Path file, String separator){ return lines(file).stream().filter(l -> !l.isBlank() && !l.startsWith("#")).map(l -> List.of(l.strip().split(separator))); }
  private static Stream<String> listed(String types){ return Stream.of(types.split(";")).map(String::strip).filter(s -> !s.isEmpty()); }
  private static boolean glob(String pattern, String name){
    var regex= new StringBuilder();
    for (var c : pattern.replace("[!", "[^").toCharArray()){ regex.append(c == '*' ? ".*" : c == '?' ? "." : "[]-^".indexOf(c) >= 0 || Character.isLetterOrDigit(c) ? String.valueOf(c) : "\\"+c); }
    return name.matches(regex.toString());
  }
  private static List<String> chosen(List<Path> files, String section, String type){
    var res= new ArrayList<String>();
    for (var file : files){
      var here= "";
      for (var line : lines(file)){
        var l= line.strip();
        var eq= l.indexOf('=');
        if (l.startsWith("[")){ here = l; }
        else if (eq > 0 && here.equals(section) && l.substring(0, eq).strip().equals(type)){ listed(l.substring(eq + 1)).forEach(res::add); }
      }
    }
    return res;
  }
  static boolean linux(Path program, String extension, Function<String,String> env){
    var home= Path.of(System.getProperty("user.home"));
    var data= Push.<Path>of(xdg(env, "XDG_DATA_HOME", "\n", home.resolve(".local").resolve("share").toString()), xdg(env, "XDG_DATA_DIRS", ":", "/usr/local/share:/usr/share"));
    var config= Push.<Path>of(xdg(env, "XDG_CONFIG_HOME", "\n", home.resolve(".config").toString()), xdg(env, "XDG_CONFIG_DIRS", ":", "/etc/xdg"));
    var apps= data.stream().map(d -> d.resolve("applications")).toList();
    var types= new ArrayList<String>();
    var weight= Integer.MIN_VALUE;
    var cleared= new HashSet<String>();
    for (var d : data){
      var globs= fields(d.resolve("mime").resolve("globs2"), ":").filter(f -> f.size() > 2 && !cleared.contains(f.get(1))).toList();
      for (var f : globs){
        var cs= f.size() > 3 && List.of(f.get(3).split(",")).contains("cs");
        var matches= !f.get(2).equals("__NOGLOBS__") && Integer.parseInt(f.get(0)) > weight && glob(cs ? f.get(2) : f.get(2).toLowerCase(Locale.ROOT), "x"+extension);
        if (matches){ weight = Integer.parseInt(f.get(0)); types.clear(); types.add(f.get(1)); }
      }
      globs.stream().filter(f -> f.get(2).equals("__NOGLOBS__")).forEach(f -> cleared.add(f.get(1)));
    }
    var parents= data.stream().flatMap(d -> fields(d.resolve("mime").resolve("subclasses"), " ")).toList();
    for (var i= 0; i < types.size(); i++){
      var t= types.get(i);
      parents.stream().filter(p -> p.get(0).equals(t) && !types.contains(p.get(1))).map(p -> p.get(1)).toList().forEach(types::add);
    }
    var desktops= new LinkedHashMap<String,Path>();
    for (var d : apps){
      if (!Files.isDirectory(d)){ continue; }
      try (var s= Files.list(d)){ s.filter(p -> p.toString().endsWith(".desktop") && Files.isRegularFile(p)).sorted().forEach(p -> desktops.putIfAbsent(p.getFileName().toString(), p)); }
      catch (IOException e){ throw new UncheckedIOException(e); }
    }
    var names= Push.of(Stream.of(Objects.requireNonNullElse(env.apply("XDG_CURRENT_DESKTOP"), "").split(":")).filter(de -> !de.isEmpty()).map(de -> de.toLowerCase(Locale.ROOT)+"-mimeapps.list").toList(), "mimeapps.list");
    var choices= Push.<Path>of(config, apps).stream().flatMap(root -> names.stream().map(root::resolve)).toList();
    for (var type : types){
      var removed= chosen(choices, "[Removed Associations]", type);
      var opening= desktops.keySet().stream().filter(n -> lines(desktops.get(n)).stream().filter(l -> l.startsWith("MimeType=")).limit(1).flatMap(l -> listed(l.substring("MimeType=".length()))).anyMatch(type::equals));
      var holder= Stream.concat(chosen(choices, "[Default Applications]", type).stream(), Stream.concat(chosen(choices, "[Added Associations]", type).stream(), opening).filter(n -> !removed.contains(n))).filter(desktops::containsKey).findFirst();
      if (holder.isPresent()){ return lines(desktops.get(holder.get())).contains("TryExec="+program.toString().replace("\\", "\\\\")); }
    }
    return false;
  }
}
