package manager;

import static java.nio.charset.StandardCharsets.UTF_8;
import static manager.Refused.check;

import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.charset.MalformedInputException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import coordinator.CapabilityEnvironment;
import coordinator.Coordinator;
import coordinator.MainsInfo;
import core.E.Literal;
import core.OtherPackages;
import naiveBackend.BackendTools;
import tools.ChildJvm;
import tools.Fs;
import tools.JavacTool;
import tools.PathClassLoader;
import tools.SourceOracle;
import userMessages.UserError;
import userMessages.Violation;

public final class Deployed implements World{
  private final Server server;
  private final Path folder;
  private final Reconciliator reconciliator= new Reconciliator(program("fearlessMessage"), Dialogs::ask, this::show);
  Deployed(Server server, Path folder){ this.server= server; this.folder= folder; }
  static Path appDir(){ return JavacTool.reqAppDir(Violation::mustUseLauncher); }
  static Path stdLib(String name){ return appDir().resolve("stdLib").resolve(name); }
  static Path program(String name){ return Path.of(ProcessHandle.current().info().command().orElseThrow()).resolveSibling(name+(Fs.isWindows() ? ".exe" : "")); }
  static Coordinator coordinator(Path project){
    return new Coordinator(){
      @Override public Optional<Path> baseCachePath(){ return Optional.of(stdLib("baseCache")); }
      @Override public BackendTools backendTools(String pkgName, SourceOracle oracle, OtherPackages other, List<Literal> core, CapabilityEnvironment capabilities){
        return BackendTools.of(pkgName, oracle, other, core, project.resolve(Coordinator.outDir), baseCachePath(), stdLib("rt"), capabilities);
      }
    };
  }
  private static <R> R refusing(java.util.function.Supplier<R> f){
    try{ return f.get(); }
    catch (UserError e){ throw new Refused(e.getMessage()); }
  }
  private static MainsInfo manifest(Proj p){ return refusing(() -> coordinator(p.folder()).manifest(p.folder())); }
  /// A shared lock of the lock file of a project is a read lock of that project, as the runtime of a main takes it.
  static void locked(Path lockFile, Runnable body){
    try (var ch= FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE); var _= ch.lock(0, Long.MAX_VALUE, true)){ body.run(); }
    catch (IOException e){ throw new UncheckedIOException(e); }
  }
  @Override public void locked(Collection<Path> projects, Runnable body){
    projects.stream().map(this::lockFile).distinct().sorted(Comparator.reverseOrder()).reduce(body, (inner, file) -> () -> locked(file, inner), (a, _) -> a).run();
  }
  @Override public void compile(Proj p){ refusing(() -> { coordinator(p.folder()).compile(p.folder(), stdLib("base"), p.kind()); return 0; }); }
  private Child child(ChildJvm jvm, IntConsumer ended){
    Thread.ofPlatform().daemon().start(() -> awaited(jvm, ended));
    return new Child(){
      public void terminate(){ jvm.kill(); }
      public void input(Path file){
        try{ jvm.send("FearlessInputFile:"+PathClassLoader.argOf(file)); }
        catch (UncheckedIOException _){}//the main ended, and the event of its end has not arrived yet: the file reaches no main
      }
    };
  }
  private void awaited(ChildJvm jvm, IntConsumer ended){
    try{
      var code= jvm.await();
      server.post(() -> ended.accept(code));
    }
    catch (InterruptedException e){ throw new Error(e); }
  }
  /// A compile that is accepted prints nothing and ends with 0: a child process that ended in another way did not accept the project.
  private static void compileEnded(int code, Consumer<byte[]> output, Runnable ended){
    if (code != 0){ output.accept(("The compile ended with the exit code "+code+" before its end.\n").getBytes(UTF_8)); }
    ended.run();
  }
  private Consumer<String> posting(Consumer<byte[]> output){ return s -> server.post(() -> output.accept(s.getBytes(UTF_8))); }
  @Override public Child startCompile(Proj p, Consumer<byte[]> output, Runnable ended){
    return child(ChildJvm.start(List.of(
      "-Djava.awt.headless=true",
      "-D"+JavacTool.appDirKey+"="+appDir(),
      "-D"+JavacTool.launcherKey+"="+JavacTool.consoleKey,
      "--enable-native-access=Commons,Coordinator",
      "-p", appDir().resolve(JavacTool.deployedModsDirName).toString(),
      "-m", "FearlessManager/manager.CompileMain",
      PathClassLoader.argOf(p.folder()), p.kind(), PathClassLoader.argOf(lockFile(p.folder()))), posting(output)), code -> compileEnded(code, output, ended));
  }
  private static String sha256(byte[] bytes){
    try{ return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
    catch (NoSuchAlgorithmException e){ throw new Error(e); }
  }
  private Path lockFile(Path project){ return folder.resolve("locks").resolve(sha256(Desk.base16(project).typed().getBytes(UTF_8))+".lock"); }
  private static List<String> attenuators(Proj p, String main){
    var listed= p.attenuators().get(main).es().stream().map(Info::text).toList();
    return listed.isEmpty() ? List.of("base.NoManager") : listed;
  }
  @Override public Child startRun(Proj p, String main, Map<String,Path> mounted, Optional<Path> input, Consumer<byte[]> output, Runnable ended){
    var locks= new LinkedHashMap<String,Path>();
    mounted.forEach((type, path) -> locks.put(type, lockFile(path)));
    var icon= Optional.ofNullable(manifest(p).mains().get(main)).flatMap(m -> m.shortcuts().stream().findFirst()).map(MainsInfo.Claim::icon).orElse("base.IconsFearless");
    var desk= List.of("-DfearlessDefaultIcon="+icon, "-DfearlessMessage.program="+PathClassLoader.argOf(program("fearlessMessage")));
    return child(Coordinator.startMain(p.folder(), stdLib("base"), main, input, mounted, locks, attenuators(p, main), desk, coordinator(p.folder()).sharedClasspath(), posting(output)), _ -> ended.run());
  }
  @Override public void checkCanRun(String name, Proj p, String main){
    check(p.kind().equals("code"), "The project \""+name+"\" is not of kind code: only a project of kind code runs a main.");
    var c= coordinator(p.folder());
    check(refusing(() -> c.state(p.folder(), "code")) == Coordinator.ProjectState.upToDate, "The project \""+name+"\" is out of date: compile it before running a main.");
    var m= manifest(p);
    var mains= m.mains().keySet();
    check(mains.contains(main), "The type \""+main+"\" is not a main of the project \""+name+"\".");
    var attenuated= p.attenuators().entries();
    attenuated.keySet().forEach(a -> check(mains.contains(a), "The record of the project lists attenuators for \""+a+"\", which is not a main."));
    attenuated.values().stream().flatMap(l -> l.es().stream()).map(Info::text).forEach(a -> check(m.attenuators().contains(a), "The record of the project lists the attenuator \""+a+"\", which is not an attenuator."));
    var data= Stream.concat(m.dataRead().stream(), m.dataEdit().stream()).collect(Collectors.toSet());
    var mounts= p.mounts().entries().keySet();
    mounts.forEach(t -> check(data.contains(t), "The record of the project mounts data on \""+t+"\", which is not a type that needs mounted data."));
    data.forEach(t -> check(mounts.contains(t), "The type \""+t+"\" needs mounted data, and the record of the project mounts no data on it."));
  }
  private static Info names(List<String> names){ return Info.list(names.stream().map(Info::msg).toList()); }
  @Override public Info packagesInfo(Proj p){
    var res= refusing(() -> coordinator(p.folder()).packages(p.folder(), p.kind()));
    return Info.map(Map.of("state", Info.msg(res.state().name()), "upToDate", names(res.upToDate()), "outOfDate", names(res.outOfDate())));
  }
  @Override public Optional<String> info(Proj p, String pkg){ return Desk.text(p.folder().resolve(Coordinator.outDir).resolve("_"+pkg+".info")); }
  @Override public String infoBase(){ return Desk.text(stdLib("baseCache").resolve("_base.info")).orElseThrow(); }
  @Override public List<String> claims(Proj p, String extension){
    return manifest(p).mains().entrySet().stream().filter(e -> Stream.concat(e.getValue().shortcuts().stream(), e.getValue().openWiths().stream()).anyMatch(c -> c.extension().equals(extension)))
      .map(Map.Entry::getKey).toList();
  }
  private static byte[] iconBytes(Proj p, MainsInfo.Claim claim){
    try{ return Coordinator.iconBytes(p.folder(), stdLib("base"), claim); }
    catch (RuntimeException _){ throw new Refused("The image of the icon \""+claim.icon()+"\" of the project at the path "+Desk.tagged(p.folder())+" can not be read: compile the project again."); }
  }
  private Path iconFile(Proj p, MainsInfo.Claim claim){
    var bytes= iconBytes(p, claim);
    var file= folder.resolve("icons").resolve(sha256(bytes)+".png");
    if (!Files.exists(file) || !Arrays.equals(Fs.of(() -> Files.readAllBytes(file)), bytes)){ Fs.ofV(() -> Files.write(file, bytes)); }
    return file;
  }
  @Override public Path claimIconFile(Proj p, String main, String extension){
    var m= manifest(p).mains().get(main);
    return iconFile(p, Stream.concat(m.shortcuts().stream(), m.openWiths().stream()).filter(c -> c.extension().equals(extension)).findFirst().orElseThrow());
  }
  @Override public Map<String,List<Path>> iconLines(List<Proj> code){
    var res= new HashMap<String,List<Path>>();
    for (var p : code){ Coordinator.claims(manifest(p)).filter(c -> !c.extension().isEmpty()).forEach(c -> res.merge(c.extension(), List.of(iconFile(p, c)), (a, b) -> Stream.concat(a.stream(), b.stream()).distinct().toList())); }
    return res;
  }
  @Override public Path assetFile(String type){
    return stdLib("base").resolve("icons").resolve(switch (type){ case "base.IconsConflict" -> "conflict.png"; case "base.IconsFearless" -> "fearless.png"; default -> throw new AssertionError(type); });
  }
  @Override public void chooseExtensions(Proj p, List<Proj> all){
    var taken= all.stream().flatMap(q -> Coordinator.claims(manifest(q))).map(MainsInfo.Claim::extension).collect(Collectors.toSet());
    refusing(() -> { coordinator(p.folder()).chooseExtensions(p.folder(), taken); return 0; });
  }
  static Function<String,String> env= System::getenv;
  private static final Pattern desktopLine= Pattern.compile("XDG_DESKTOP_DIR=\"(\\$HOME)?(/.*)\"");
  // On Linux the desktop of a person is the folder of the last XDG_DESKTOP_DIR line of the file user-dirs.dirs, and "Desktop" in the home folder with no such line.
  // A translated desk names the folder in its language, and a desk with no desktop names the home folder.
  private static Optional<Path> desktop(){
    var home= Path.of(System.getProperty("user.home"));
    var named= Stream.<Path>empty();
    if (Fs.isLinux()){
      var file= Optional.of(Objects.requireNonNullElse(env.apply("XDG_CONFIG_HOME"), "")).filter(s -> !s.isBlank()).map(Path::of).filter(Path::isAbsolute).orElse(home.resolve(".config")).resolve("user-dirs.dirs");
      named = lines(file).stream().map(l -> desktopLine.matcher(l.strip())).filter(Matcher::matches)
        .map(m -> Path.of((m.group(1) == null ? "" : home.toString())+m.group(2).replaceAll("\\\\(.)", "$1")).normalize());
    }
    return Optional.of(named.reduce((_, last) -> last).orElse(home.resolve("Desktop"))).filter(d -> Files.isDirectory(d) && !d.equals(home));
  }
  private static List<String> lines(Path file){
    try{ return Files.isRegularFile(file) ? Files.readAllLines(file) : List.of(); }
    catch (MalformedInputException _){ return List.of(); }
    catch (IOException e){ throw new UncheckedIOException(e); }
  }
  @Override public void createShortcuts(Proj p){
    var target= desktop().orElse(p.folder().getParent());
    for (var name : Coordinator.shortcutNames(manifest(p))){
      var file= target.resolve(name);
      if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)){ continue; }
      try{ Files.writeString(file, "\n"); }
      catch (IOException _){ throw new Refused("The shortcut file "+Desk.tagged(file)+" can not be created."); }
    }
  }
  @Override public void startReconcile(Map<String,Path> icons, Set<String> asked, Runnable ended){ reconciliator.start(icons, asked, ended); }
  @Override public void endReconciles(){ reconciliator.end(); }
  @Override public void show(String error){ if (!GraphicsEnvironment.isHeadless()){ Dialogs.show(error); } }
  @Override public void pick(List<Opener> openers, Consumer<Optional<Opener>> picked){ Dialogs.pick(openers, o -> server.post(() -> picked.accept(o))); }
}
