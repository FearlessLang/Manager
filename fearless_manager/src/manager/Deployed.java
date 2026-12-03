package manager;

import static java.nio.charset.StandardCharsets.UTF_8;
import static manager.Refused.check;

import java.io.IOException;
import java.lang.ProcessBuilder.Redirect;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import coordinator.CapabilityEnvironment;
import coordinator.Coordinator;
import coordinator.MainsInfo;
import core.E.Literal;
import core.OtherPackages;
import fileAssociations.FileAssociations;
import fileAssociations.Reconciliator;
import naiveBackend.BackendTools;
import tools.ChildJvm;
import tools.Fs;
import tools.JavacTool;
import tools.PathClassLoader;
import tools.SourceOracle;
import userMessages.UserError;
import userMessages.Violation;
import utils.Box;

/// The World of the deployed fearlessManager: the Coordinator, a child process for each compile and for each main, and fearlessOnClick.
public final class Deployed implements World{
  private final Server server;
  private final Path folder;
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
  private static Stream<MainsInfo.Claim> chosen(MainsInfo m){ return Coordinator.claims(m).filter(c -> !c.extension().isEmpty()); }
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
      PathClassLoader.argOf(p.folder()), p.kind()), posting(output)), code -> compileEnded(code, output, ended));
  }
  private Path lockFile(Path project){
    try{ return folder.resolve("locks").resolve(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Desk.base16(project).typed().getBytes(UTF_8)))+".lock"); }
    catch (NoSuchAlgorithmException e){ throw new Error(e); }
  }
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
  @Override public void checkCanRun(Proj p, String main){
    check(p.kind().equals("code"), "The project \""+p.folder().getFileName()+"\" is not of kind code: only a project of kind code runs a main.");
    var c= coordinator(p.folder());
    check(refusing(() -> c.state(p.folder(), "code")) == Coordinator.ProjectState.upToDate, "The project \""+p.folder().getFileName()+"\" is out of date: compile it before running a main.");
    var m= manifest(p);
    var mains= m.mains().keySet();
    check(mains.contains(main), "The type \""+main+"\" is not a main of the project \""+p.folder().getFileName()+"\".");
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
  @Override public List<String> claimedExtensions(Proj p){
    return chosen(manifest(p)).map(MainsInfo.Claim::extension).filter(e -> !e.matches("fearless|fapp[0-9]{3}|ffile[0-9]{3}")).distinct().toList();
  }
  private static byte[] iconBytes(Proj p, MainsInfo.Claim claim){
    try{ return Coordinator.iconBytes(p.folder(), stdLib("base"), claim); }
    catch (UncheckedIOException _){ throw new Refused("The image of the icon \""+claim.icon()+"\" of the project \""+p.folder().getFileName()+"\" can not be read: compile the project again."); }
  }
  private Path iconFile(Proj p, MainsInfo.Claim claim){
    try{
      var bytes= iconBytes(p, claim);
      var file= folder.resolve("icons").resolve(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))+".png");
      Files.write(file, bytes);
      return file;
    }
    catch (NoSuchAlgorithmException e){ throw new Error(e); }
    catch (IOException e){ throw new UncheckedIOException(e); }
  }
  @Override public Path claimIconFile(Proj p, String main, String extension){
    var m= manifest(p).mains().get(main);
    return iconFile(p, Stream.concat(m.shortcuts().stream(), m.openWiths().stream()).filter(c -> c.extension().equals(extension)).findFirst().orElseThrow());
  }
  @Override public Map<String,List<Path>> iconLines(List<Proj> code){
    var res= new HashMap<String,List<Path>>();
    for (var p : code){ chosen(manifest(p)).forEach(c -> res.merge(c.extension(), List.of(iconFile(p, c)), (a, b) -> Stream.concat(a.stream(), b.stream()).distinct().toList())); }
    return res;
  }
  @Override public Path assetFile(String type){
    check(type.equals("base.IconsConflict"), "No asset file for "+type);
    return stdLib("base").resolve("icons").resolve("conflict.png");
  }
  @Override public void chooseExtensions(Proj p, List<Proj> all){
    var taken= all.stream().flatMap(q -> Coordinator.claims(manifest(q))).map(MainsInfo.Claim::extension).collect(Collectors.toSet());
    refusing(() -> { coordinator(p.folder()).chooseExtensions(p.folder(), taken); return 0; });
  }
  @Override public void createShortcuts(Proj p){
    var desktop= Path.of(System.getProperty("user.home"), "Desktop");
    var target= Files.isDirectory(desktop) ? desktop : p.folder().getParent();
    for (var name : Coordinator.shortcutNames(manifest(p))){
      var file= target.resolve(name);
      if (!Files.exists(file)){ Fs.writeUtf8(file, "\n"); }
    }
  }
  private static Process onClick(String... args){
    try{ return new ProcessBuilder(Stream.concat(Stream.of(program("fearlessOnClick").toString()), Stream.of(args)).toList()).redirectOutput(Redirect.DISCARD).redirectError(Redirect.DISCARD).start(); }
    catch (IOException e){ throw new UncheckedIOException(e); }
  }
  @Override public void startReconcile(){ onClick("Reconcile", Desk.base16(assetFile("base.IconsConflict")).typed()); }
  @Override public boolean thisVersionHoldsFearless(){
    var res= new Box<>(false);
    FileAssociations.locked(() -> res.set(Reconciliator.identity.equals(FileAssociations.holders(List.of(".fearless")).get(".fearless"))
      && FileAssociations.commandOf(Reconciliator.identity).equals(Optional.of(program("fearlessOnClick")))));
    return res.get();
  }
}
