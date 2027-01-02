package manager;

import static java.nio.charset.StandardCharsets.UTF_8;
import static manager.Refused.check;
import static manager.Refused.refusing;

import java.io.ByteArrayOutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import manager.Message.Base16;
import manager.Message.Target;
import manager.Message.Verb;
import manager.Reconciliator.WrongExtension;
import manager.World.Opener;
import manager.World.Proj;
import tools.Fs;
import userMessages.UserError;
import utils.DistinctBy;
import utils.OneOr;

public final class Manager{
  public interface Connection{
    void send(byte[] bytes);
    boolean behind();
    void close();
  }
  record Queued(Message message, Optional<Connection> connection, boolean opened){
    Queued(Message message, Optional<Connection> connection){ this(message, connection, message.verb() == Verb.Open); }
    Queued with(Message next){ return new Queued(next, connection, opened); }
  }
  private static final class Running{
    final Message message;
    final ByteArrayOutputStream output= new ByteArrayOutputStream();
    World.Child child;
    Running(Message message){ this.message= message; }
  }
  final World world;
  final Path folder;
  final Runnable onQuit;
  volatile Info projectsInfo= Info.empty;
  TreeMap<String,String> names= new TreeMap<>();
  final ArrayDeque<Queued> queue= new ArrayDeque<>();
  final ArrayList<Queued> followers= new ArrayList<>();
  final LinkedHashMap<Base16,Running> longLived= new LinkedHashMap<>();
  private List<Object> told= List.of(Info.empty, Map.of());
  boolean quit= false;
  public Manager(World world, Path folder, Runnable onQuit){ this.world= world; this.folder= folder; this.onQuit= onQuit; }
  static byte[] word(String text){ return ("\0"+text+"\0").getBytes(UTF_8); }
  static byte[] escaped(byte[] bytes){
    var res= new ByteArrayOutputStream();
    for (var b : bytes){ res.write(b); if (b == 0){ res.write(0); } }
    return res.toByteArray();
  }
  private static void answer(Optional<Connection> c, String word, String text){ c.ifPresent(k -> { k.send(word(word)); k.send(escaped(text.getBytes(UTF_8))); k.close(); }); }
  private void applied(Queued q, String text){ answer(q.connection(), "Applied\n", text); }
  private void refused(Queued q, Refused e){
    answer(q.connection(), "Refused\n", e.getMessage());
    if (q.opened()){ world.show(e.getMessage()); }
  }
  private List<Info> projects(){ return projectsInfo.es(); }
  private static String pathOf(Info project){ return project.get("path").text(); }
  private static Set<String> paths(Info projects){ return projects.es().stream().map(Manager::pathOf).collect(Collectors.toSet()); }
  private Optional<Info> get(Base16 b){ return OneOr.opt("two projects at one path", projects().stream().filter(p -> Desk.base16(pathOf(p)).equals(b))); }
  private Proj proj(Base16 b){ return new Proj(get(b).orElseThrow()); }
  private static Optional<Base16> base16Of(Map<String,String> names, String name){
    return OneOr.opt("two projects with one name", names.entrySet().stream().filter(e -> e.getValue().equals(name))).map(e -> Desk.base16(e.getKey()));
  }
  void queued(Message... ms){ for (var i= ms.length-1; i >= 0; i -= 1){ queue.addFirst(new Queued(ms[i], Optional.empty())); } }
  private List<String> mounted(Base16 b){ return get(b).orElseThrow().get("mounts").entries().values().stream().map(Info::text).toList(); }
  private boolean isRun(Running r){ return r.message.verb() == Verb.Run; }
  private Stream<Base16> runsMounting(String name){
    return longLived.entrySet().stream().filter(e -> isRun(e.getValue()) && mounted(e.getKey()).contains(name)).map(Map.Entry::getKey);
  }
  private void endMainsMounting(String name){ queued(runsMounting(name).map(m -> Message.of(Verb.TerminatePath, m)).toArray(Message[]::new)); }
  public void receive(String text, Connection c){
    var m= Message.parse(text);
    if (m.isEmpty()){
      answer(Optional.of(c), "Refused\n", "The text sent to the Fearless manager is not a Message.\nA path in a Message is absolute, and no name in the path is empty, \".\" or \"..\".");
      return;
    }
    queue.addLast(new Queued(m.get(), Optional.of(c)));
    drain();
  }
  void compileGui(){ shown(() -> {
    var gui= base16Of(names, "manager_gui").map(this::proj);
    var ready= gui.isEmpty() || world.packagesInfo(gui.get()).get("state").text().equals("upToDate");
    if (!ready){ queued(Message.of(Verb.Compile, new Target.Name("manager_gui"))); }
  }); }
  public void tray(){ world.tray(() -> picked(Message.of(Verb.Run, new Target.Name("manager_gui"), "manager_gui.ManagerGui")), () -> picked(Message.of(Verb.Quit))); }
  private void picked(Message m){
    queue.addLast(new Queued(m, Optional.empty(), true));
    drain();
  }
  public void closed(Connection c){
    followers.removeIf(f -> f.connection().orElseThrow() == c);
    c.close();
  }
  public void drain(){
    while (!quit && !queue.isEmpty()){ step(queue.pollFirst()); }
    queue.forEach(w -> refused(w, new Refused("The Fearless manager is quitting.")));
    queue.clear();
    var now= List.<Object>of(projectsInfo, Map.copyOf(names));
    if (now.equals(told)){ return; }
    told = now;
    followers.stream().filter(f -> f.message().verb() == Verb.Changes).forEach(f -> f.connection().orElseThrow().send(word("Changed\n")));
  }
  private void step(Queued q){
    try{ refusing(() -> { story(q); return 0; }); }
    catch (Refused e){ refused(q, e); }
  }
  private void story(Queued q){
    var m= q.message();
    if (m.targets().stream().anyMatch(t -> t instanceof Target.Name)){ queue.addFirst(q.with(m.withTargets(this::full))); return; }
    switch (m.verb()){
      case EditMetadata -> editMetadataStory(q);
      case Metadata -> applied(q, projectsInfo.str());
      case Names -> applied(q, byBusy().str());
      case TerminatePath -> terminate(q);
      case Changes -> follow(q);
      case RefreshCache -> refreshCache(q);
      case Open -> open(q);
      case Quit -> quit(q);
      case Follow -> { checkFull(m.full()); follow(q); }
      case DeleteCache -> { deleteCache(m.full()); applied(q, ""); }
      case Packages -> { checkFull(m.full()); applied(q, world.packagesInfo(proj(m.full().path())).str()); }
      case PackageInfo -> applied(q, packageInfo(m.full(), m.words().getFirst()));
      case Compile -> { compile(m); applied(q, ""); }
      case Run -> { run(m); applied(q, ""); }
      default -> queue.addFirst(q.with(delegate(m)));
    }
  }
  private void follow(Queued q){
    followers.add(q);
    q.connection().orElseThrow().send(word("Applied\n"));
  }
  private Info byBusy(){
    var busy= new TreeMap<String,Info>();
    var available= new TreeMap<String,Info>();
    names.forEach((tagged, name) -> (longLived.containsKey(Desk.base16(tagged)) || runsMounting(name).findAny().isPresent() ? busy : available).put(name, Info.msg(tagged)));
    return Info.map(Map.of("busy", Info.map(busy), "available", Info.map(available)));
  }
  private void checkFull(Target.Full t){
    check(get(t.path()).isPresent(), "No registered project is at the path "+Desk.tagged(t.path())+".");
    var current= nameOf(t.path()).filter(t.name()::equals).isPresent() && base16Of(names, t.name()).filter(t.path()::equals).isPresent();
    if (!current){ throw refreshing("The name \""+t.name()+"\" is not the name of the project at the path "+Desk.tagged(t.path())+"."); }
  }
  private Optional<String> nameOf(Base16 b){
    try{ return Desk.projectName(Desk.path(b)); }
    catch (Refused e){ throw refreshing(e.getMessage()); }
  }
  private void checkNotBusy(Target.Full t){
    checkFull(t);
    checkNotBusy("The project \""+t.name()+"\"", t.path());
  }
  private void checkNotBusy(String project, Base16 b){
    var r= longLived.get(b);
    if (r != null){ throw new Refused(project+" is busy: "+(isRun(r) ? "the main \""+r.message.words().getFirst()+"\" is running." : "a compile is running.")); }
  }
  private Refused refreshing(String text){
    queued(Message.of(Verb.RefreshCache));
    return new Refused(text);
  }
  private Refused noName(String name){ return refreshing("The name \""+name+"\" is not the name of any registered project."); }
  private Target full(Target t){
    if (t instanceof Target.Full){ return t; }
    return new Target.Full(t.name(), base16Of(names, t.name()).orElseThrow(() -> noName(t.name())));
  }
  private Message delegate(Message m){
    m.targets().forEach(t -> checkFull((Target.Full)t));
    return switch (m.verb()){
      case EditMetadataFile -> Message.editMetadata(Desk.text(Desk.path(m.path().orElseThrow())).flatMap(Info::parse)
        .orElseThrow(() -> new Refused("The file at "+Desk.tagged(m.path().orElseThrow())+" does not hold an Info.")));
      case Register -> register(m.path().orElseThrow());
      case ForgetPath -> forget(get(m.path().orElseThrow()).orElseThrow(() -> new Refused("No registered project is at the path "+Desk.tagged(m.path().orElseThrow())+".")));
      case Forget -> Message.of(Verb.ForgetPath, m.full().path());
      case Terminate -> Message.of(Verb.TerminatePath, m.full().path());
      case Kind -> edited(m, p -> p.with("kind", Info.msg(m.words().getFirst())));
      case Mount -> edited(m, p -> p.with("mounts", p.get("mounts").with(m.words().getFirst(), Info.msg(m.targets().get(1).name()))));
      case Unmount -> edited(m, p -> p.with("mounts", p.get("mounts").without(m.words().getFirst())));
      case Attenuate -> edited(m, p -> p.with("attenuators", attenuators(p.get("attenuators"), m.words())));
      default -> throw new AssertionError(m.verb());
    };
  }
  private Message forget(Info gone){ return Message.editMetadata(Info.list(projects().stream().filter(p -> p != gone).toList())); }
  private static Info attenuators(Info old, List<String> words){
    if (words.size() == 1){ return old.without(words.getFirst()); }
    return old.with(words.getFirst(), Info.list(words.stream().skip(1).map(Info::msg).toList()));
  }
  private Message edited(Message m, java.util.function.UnaryOperator<Info> f){
    var p= get(m.full().path()).orElseThrow();
    return Message.editMetadata(Info.list(projects().stream().map(o -> o == p ? f.apply(p) : o).toList()));
  }
  private Message register(Base16 b){
    var path= Desk.path(b);
    if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)){ return registerZip(path); }
    var tagged= Desk.tagged(b);
    if (paths(projectsInfo).contains(tagged)){ return Message.of(Verb.RefreshCache); }
    var p= Info.map(Map.of("path", Info.msg(tagged), "kind", Info.msg("idle"), "mounts", Info.empty, "attenuators", Info.empty));
    return Message.editMetadata(Info.list(Stream.concat(projects().stream(), Stream.of(p)).toList()));
  }
  private Message registerZip(Path zip){
    var name= Desk.zipProjectName(zip);
    check(name.isPresent(), "No fearless project is at the path "+Desk.tagged(zip)+".");
    if (names.containsValue(name.get())){ throw refreshing("The zip file at the path "+Desk.tagged(zip)+" is not registered: a registered project already has the name \""+name.get()+"\"."); }
    var taken= Stream.concat(Stream.of(folder), paths(projectsInfo).stream().map(Desk::path));
    check(taken.noneMatch(o -> Desk.sameOrInside(zip.getParent(), o)), "The zip file at the path "+Desk.tagged(zip)+" is not registered: that zip file is inside a registered project or inside the folder of the manager.");
    var folder= Desk.folderOf(zip);
    check(!Files.exists(folder, LinkOption.NOFOLLOW_LINKS), "The zip file at the path "+Desk.tagged(zip)+" can not get a folder of its own: something is already at the path "+Desk.tagged(folder)+".");
    Fs.ofV(() -> Desk.moveInFolder(zip));
    return Message.of(Verb.Register, Desk.base16(folder));
  }
  private static void checkProject(Info p){
    var keys= List.of("attenuators", "kind", "mounts", "path");
    var all= "a project has the keys attenuators, kind, mounts and path.";
    var aType= " is not the name of a type with its package, such as my_game.Player.";
    p.entries().keySet().forEach(k -> check(keys.contains(k), quoted(k)+" is not a key of a project: "+all));
    check(!pathOf(p).isEmpty(), "A project has no path: "+all);
    var project= "the project at the path "+pathOf(p);
    keys.forEach(k -> check(p.entries().containsKey(k), "In "+project+" there is no "+k+": "+all));
    check(Desk.canonical(pathOf(p)), "In "+project+" that path is wrong: a path is written as Str:\"..\", it is absolute, and no name in the path is empty, \".\" or \"..\".");
    check(Set.of("idle", "code", "data").contains(p.get("kind").text()), value(p.get("kind"), "The kind of "+project)+" is not a kind: a kind is idle, code or data.");
    Stream.of("mounts", "attenuators").forEach(k -> check(p.get(k) == Info.empty || p.get(k) instanceof Info.Mapping, "In "+project+" the "+k+" are neither null nor a map {..}."));
    p.get("mounts").entries().forEach((type, data) -> {
      check(Message.isTypeName(type), quoted(type)+aType);
      check(Message.isProjectName(data.text()), value(data, "The mount of "+quoted(type))+" is not the name of a project: a name has only a to z, 0 to 9 and _, starts with no digit, and is not a reserved name such as con.");
    });
    p.get("attenuators").entries().forEach((main, as) -> {
      check(Message.isTypeName(main), quoted(main)+aType);
      check(as == Info.empty || as instanceof Info.Lst, "The attenuators of "+quoted(main)+" are neither null nor a list [..].");
      as.es().forEach(a -> check(Message.isTypeName(a.text()), value(a, "An attenuator of "+quoted(main))+aType));
    });
  }
  private static String value(Info i, String of){ return i instanceof Info.Msg(var text) ? quoted(text) : of+" is "+i.str()+", which"; }
  private static String quoted(String text){ return "\""+text+"\""; }
  private void editMetadataStory(Queued q){
    var before= projects();
    editMetadata(q.message().info(), t -> Desk.removeFearlessOut(Desk.path(t)));
    applied(q, "");
    reconcile(projects().stream().filter(p -> !before.contains(p)).toList(), () -> {});
  }
  void editMetadata(Info info, Consumer<String> registered){
    var invalid= "The new record of the registered projects is not valid";
    var es= info.es();
    check(info == Info.empty || info instanceof Info.Lst, invalid+": it is not a list [..] of projects.");
    es.forEach(Manager::checkProject);
    check(paths(info).size() == es.size(), invalid+": two projects have the same path.");
    var old= paths(projectsInfo);
    var newNames= new TreeMap<String,String>();
    for (var t : paths(info)){
      var name= old.contains(t) ? Optional.ofNullable(names.get(t)) : Desk.projectName(Desk.path(t));
      name.ifPresent(n -> newNames.put(t, n));
    }
    var twice= newNames.values().stream().filter(n -> Collections.frequency(newNames.values(), n) > 1).findFirst();
    if (twice.isPresent()){ throw refreshing(invalid+": two projects have the name \""+twice.get()+"\"."); }
    longLived.forEach((b, r) -> checkSameProjects(info, b, r));
    var fresh= paths(info).stream().filter(t -> !old.contains(t)).toList();
    fresh.forEach(t -> consistent(t, newNames, info));
    fresh.forEach(registered);
    var next= folder.resolve("projects.tmp");
    Fs.writeUtf8(next, info.str());
    Fs.ofV(() -> Files.move(next, folder.resolve("projects.info"), StandardCopyOption.ATOMIC_MOVE));
    names = newNames;
    projectsInfo = info;
  }
  private void checkSameProjects(Info next, Base16 b, Running r){
    var name= r.message.target().name();
    if (!sameProject(next, b)){ checkNotBusy("The project \""+name+"\"", b); }
    if (!isRun(r)){ return; }
    var sameMounted= mounted(b).stream().allMatch(n -> base16Of(names, n).filter(m -> sameProject(next, m)).isPresent());
    check(sameMounted, "The change touches a project used by the running main \""+r.message.words().getFirst()+"\" of the project \""+name+"\".");
  }
  private boolean sameProject(Info next, Base16 b){ return get(b).filter(next.es()::contains).isPresent(); }
  private void consistent(String tagged, Map<String,String> names, Info next){
    var path= Desk.path(tagged);
    check(names.containsKey(tagged) && !Desk.sameOrInside(path, folder), "No fearless project is at the path "+tagged+".");
    var others= paths(next).stream().filter(t -> !t.equals(tagged)).map(Desk::path);
    check(others.noneMatch(o -> Desk.sameOrInside(path, o) || Desk.sameOrInside(o, path)), "The path "+tagged+" is the path of a registered project, or is inside one, or holds one.");
    check(Desk.folderTimeChanges(path), "At the path "+tagged+" the time of a folder does not change when a file is added to that folder.");
  }
  private void terminate(Queued q){
    var b= q.message().path().orElseThrow();
    var r= longLived.get(b);
    if (r != null){ end(b, r); applied(q, ""); return; }
    var name= Optional.ofNullable(names.get(Desk.tagged(b))).filter(n -> runsMounting(n).findAny().isPresent());
    check(name.isPresent(), "The project at the path "+Desk.tagged(b)+" is not busy.");
    endMainsMounting(name.get());
    applied(q, "");
  }
  private void end(Base16 b, Running r){
    r.child.terminate();
    ended(b, r);
  }
  private boolean ended(Base16 b, Running r){
    if (!longLived.remove(b, r)){ return false; }
    if (r.output.size() > 0){
      shown(() -> compileResult(proj(b).folder(), "CompileError\n"+r.output.toString(UTF_8)));
      endMainsMounting(r.message.target().name());
    }
    toFollowers(b, word("Terminated\n"));
    return true;
  }
  private void deleteCache(Target.Full t){
    checkNotBusy(t);
    check(runsMounting(t.name()).findAny().isEmpty(), "The project \""+t.name()+"\" is busy: a running main mounts it.");
    Desk.removeFearlessOut(Desk.path(t.path()));
  }
  private String packageInfo(Target.Full t, String pkg){
    checkFull(t);
    return world.info(proj(t.path()), pkg).orElseThrow(() -> new Refused("The package \""+pkg+"\" of the project \""+t.name()+"\" has no info file."));
  }
  private TreeMap<String,String> deskNames(){
    var all= paths(projectsInfo).stream().collect(Collectors.toMap(t -> t, Manager::nameNow));
    var res= new TreeMap<String,String>();
    all.forEach((t, n) -> n.filter(name -> all.values().stream().filter(o -> o.equals(n)).count() == 1).ifPresent(name -> res.put(t, name)));
    return res;
  }
  private static Optional<String> nameNow(String tagged){
    try{ return Desk.projectName(Desk.path(tagged)); }
    catch (Refused|UncheckedIOException _){ return Optional.empty(); }
  }
  private boolean sameNames(Map<String,String> next, Base16 b, Running r){
    return base16Of(next, r.message.target().name()).filter(b::equals).isPresent()
      && (!isRun(r) || mounted(b).stream().allMatch(n -> base16Of(next, n).equals(base16Of(names, n))));
  }
  private void refreshCache(Queued q){
    var next= deskNames();
    Map.copyOf(longLived).forEach((b, r) -> { if (!sameNames(next, b, r)){ end(b, r); } });
    names = next;
    applied(q, "");
  }
  private void quit(Queued q){
    Map.copyOf(longLived).forEach(this::end);
    world.endReconciles();
    quit = true;
    onQuit.run();
    applied(q, "");
  }
  private List<Connection> toFollowers(Base16 b, byte[] bytes){
    var res= followers.stream().filter(f -> f.message().verb() == Verb.Follow && f.message().full().path().equals(b)).map(f -> f.connection().orElseThrow()).toList();
    res.forEach(c -> c.send(bytes));
    return res;
  }
  private BooleanSupplier print(Base16 b, Running r, byte[] bytes){
    if (longLived.get(b) != r){ return () -> false; }
    var to= toFollowers(b, escaped(bytes));
    return () -> to.stream().anyMatch(Connection::behind);
  }
  private void started(Base16 b, Running r){
    longLived.put(b, r);
    var m= r.message;
    toFollowers(b, word(m.verb()+" "+m.full().typed()+(isRun(r) ? " "+m.words().getFirst()+" "+m.path().map(Base16::typed).orElse("NoFile") : "")+"\n"));
  }
  private void compile(Message m){
    checkNotBusy(m.full());
    var b= m.full().path();
    var r= new Running(m);
    r.child = world.startCompile(proj(b), bytes -> compileOutput(b, r, bytes), () -> compileEnded(b, r));
    started(b, r);
  }
  private BooleanSupplier compileOutput(Base16 b, Running r, byte[] bytes){
    if (longLived.get(b) == r && r.output.size() == 0){ toFollowers(b, word("CompileError\n")); }
    r.output.writeBytes(bytes);
    return print(b, r, bytes);
  }
  private void compileEnded(Base16 b, Running r){
    if (ended(b, r) && r.output.size() == 0){ accepted(proj(b)); }
    drain();
  }
  private static void compileResult(Path project, String result){ if (Files.isDirectory(project)){ Fs.writeUtf8(project.resolve(".fearless_out").resolve("last_compile_result.txt"), result); } }
  private static boolean associationFailed(Proj p){ return Desk.text(p.folder().resolve(".fearless_out").resolve("last_compile_result.txt")).filter(t -> t.startsWith("AssociationError\n")).isPresent(); }
  private void accepted(Proj p){
    shown(() -> {
      world.chooseExtensions(p, projects().stream().map(Proj::new).toList());
      reconcile(List.of(p.info()), () -> { if (!associationFailed(p)){ world.shortcuts(p); } });
    });
  }
  private void shown(Runnable step){
    try{ refusing(() -> { step.run(); return 0; }); }
    catch (Refused e){ world.show(e.getMessage()); }
  }
  private void runEnded(Base16 b, Running r){
    ended(b, r);
    drain();
  }
  private void run(Message m){
    var t= m.full();
    var b= t.path();
    var main= m.words().getFirst();
    var running= Optional.ofNullable(longLived.get(b)).filter(r -> isRun(r) && r.message.words().getFirst().equals(main));
    if (running.isPresent()){
      checkFull(t);
      m.path().ifPresent(f -> running.get().child.input(Desk.path(f)));
      return;
    }
    checkNotBusy(t);
    var p= proj(b);
    world.checkCanRun(t.name(), p, main);
    var mounts= new TreeMap<String,Path>();
    p.mounts().entries().forEach((type, name) -> mounts.put(type, Desk.path(checkMounted(name.text()))));
    world.locked(mounts.values(), () -> {
      mounted(b).forEach(this::compileMounted);
      var r= new Running(m);
      r.child = world.startRun(p, main, mounts, m.path().map(Desk::path), bytes -> print(b, r, bytes), () -> runEnded(b, r));
      started(b, r);
    });
  }
  private Base16 checkMounted(String name){
    var b= base16Of(names, name).orElseThrow(() -> noName(name));
    checkFull(new Target.Full(name, b));
    check(get(b).orElseThrow().get("kind").text().equals("data"), "The mounted project \""+name+"\" is not of kind data.");
    checkNotBusy("The mounted project \""+name+"\"", b);
    return b;
  }
  private void compileMounted(String name){
    try{ world.compile(proj(base16Of(names, name).orElseThrow())); }
    catch (Refused e){
      endMainsMounting(name);
      throw e;
    }
  }
  private List<Proj> code(){ return projects().stream().filter(p -> p.get("kind").text().equals("code")).map(Proj::new).toList(); }
  private void open(Queued q){
    var file= q.message().path().orElseThrow();
    var openers= openers(file);
    if (openers.isEmpty() && names.size() < projects().size()){ queued(Message.of(Verb.RefreshCache)); }
    check(!openers.isEmpty(), "No main of a registered fearless project opens the file "+Desk.tagged(file)+".");
    if (openers.size() == 1){ queue.addFirst(q.with(openers.getFirst().message())); return; }
    world.pick(openers, o -> picked(q, o));
  }
  private void picked(Queued q, Optional<Opener> o){
    o.ifPresentOrElse(p -> queue.addLast(q.with(p.message())), () -> q.connection().ifPresent(Connection::close));
    drain();
  }
  private List<Opener> openers(Base16 file){
    var path= Desk.path(file);
    var name= Optional.ofNullable(path.getFileName()).map(Path::toString).orElse("");
    if (name.endsWith(".fearless") && Message.isProjectName(name.substring(0, name.length()-".fearless".length()))){
      return List.of(new Opener(world.assetFile("base.IconsFearless"), Message.of(Verb.Register, Desk.base16(path.getParent()))));
    }
    var extension= name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT);
    if (!name.contains(".") || !extension.matches("[a-z0-9]{1,16}")){ return List.of(); }
    return code().stream().filter(p -> names.containsKey(pathOf(p.info()))).flatMap(p -> claims(p, extension).gather(DistinctBy.of(World.Claim::main)).map(c -> opener(p, c, file))).toList();
  }
  private Stream<World.Claim> claims(Proj p, String extension){ return world.claims(p).stream().filter(c -> c.extension().equals(extension)); }
  private Opener opener(Proj p, World.Claim c, Base16 file){
    var target= new Target.Full(names.get(pathOf(p.info())), Desk.base16(p.folder()));
    return new Opener(c.icon(), new Message(Verb.Run, List.of(target), Optional.of(file), List.of(c.main()), Info.empty));
  }
  private List<Proj> claiming(){ return code().stream().filter(p -> !associationFailed(p)).toList(); }
  void reconcile(List<Info> asking, Runnable ended){ world.startReconcile(() -> { associate(asking); ended.run(); }); }
  private void associate(List<Info> asking){
    try{ refusing(() -> { associated(asking); return true; }); }
    catch (WrongExtension e){ blame(asking, Optional.of(e.extension), e.getMessage()); }
    catch (Refused e){ blame(asking, Optional.empty(), e.getMessage()); }
    catch (RuntimeException | Error e){ blame(asking, Optional.empty(), UserError.crash(e)); }
  }
  private void associated(List<Info> asking){
    var icons= new TreeMap<String,Path>(Map.of("fearless", world.assetFile("base.IconsFearless")));
    var asked= new HashSet<String>();
    for (var p : claiming()){
      for (var c : world.claims(p)){
        icons.merge(c.extension(), c.icon(), (a, b) -> a.equals(b) ? a : world.assetFile("base.IconsConflict"));
        if (asking.contains(p.info())){ asked.add(c.extension()); }
      }
    }
    world.associate(icons, asked, () -> { if (!quit){ reconcile(asking, () -> {}); } });
  }
  private void blame(List<Info> asking, Optional<String> extension, String problem){
    var blamed= extension.map(e -> claiming().stream().filter(p -> claims(p, e).findAny().isPresent()).toList()).orElseGet(() -> asking.stream().filter(projects()::contains).map(Proj::new).toList());
    if (blamed.isEmpty()){ world.show(problem); return; }
    var text= blamed.stream().map(p -> "The project at the path\n"+Desk.tagged(p.folder())+"\nis not compiled"+extension.map(e -> ", because of "+claims(p, e).map(World.Claim::text).collect(Collectors.joining(", "))).orElse("")+".\n").collect(Collectors.joining())+problem;
    blamed.forEach(p -> compileResult(p.folder(), "AssociationError\n"+text));
    world.show(text);
    associate(asking.stream().filter(i -> !blamed.contains(new Proj(i))).toList());
  }
}
