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
    volatile boolean terminated= false;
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
  private boolean waiting= false;
  private final ArrayList<Queued> ending= new ArrayList<>();
  private final ArrayList<Queued> picking= new ArrayList<>();
  public Manager(World world, Path folder, Runnable onQuit){ this.world= world; this.folder= folder; this.onQuit= onQuit; }
  static byte[] word(String text){ return ("\0"+text+"\0").getBytes(UTF_8); }
  static byte[] escaped(byte[] bytes){
    var res= new ByteArrayOutputStream();
    for (var b : bytes){ res.write(b); if (b == 0){ res.write(0); } }
    return res.toByteArray();
  }
  private static void answer(Optional<Connection> c, String word, String text){ c.ifPresent(k -> { k.send(word(word)); k.send(escaped(text.getBytes(UTF_8))); }); }
  private void applied(Queued q, String text){ answer(q.connection(), "Applied\n", text); }
  private static void refused(Optional<Connection> c, Refused e){ answer(c, "Refused\n", e.getMessage()); }
  private void refused(Queued q, Refused e){
    refused(q.connection(), e);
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
      refused(Optional.of(c), new Refused("The text sent to the Fearless manager is not a Message."));
      c.close();
      return;
    }
    queue.addLast(new Queued(m.get(), Optional.of(c)));
    drain();
  }
  public void tray(){ world.tray(() -> picked(Message.of(Verb.Run, new Target.Name("manager_gui"), "manager_gui.ManagerGui")), () -> picked(Message.of(Verb.Quit))); }
  private void picked(Message m){
    queue.addLast(new Queued(m, Optional.empty(), true));
    drain();
  }
  public void closed(Connection c){
    followers.removeIf(f -> f.connection().orElseThrow() == c);
    queue.removeIf(q -> Set.of(Verb.Follow, Verb.Changes).contains(q.message().verb()) && q.connection().filter(k -> k == c).isPresent());
    c.close();
    drain();
  }
  public void drain(){
    while (!quit && !queue.isEmpty() && step()){ afterStory(); }
    if (quit){ queue.forEach(w -> { refused(w, new Refused("The Fearless manager is quitting.")); w.connection().ifPresent(Connection::close); }); queue.clear(); }
    afterStory();
  }
  private void afterStory(){
    var now= List.<Object>of(projectsInfo, Map.copyOf(names));
    if (now.equals(told)){ return; }
    told = now;
    followers.stream().filter(f -> f.message().verb() == Verb.Changes).forEach(f -> f.connection().orElseThrow().send(word("Changed\n")));
  }
  private boolean kept(Connection c){ return Stream.of(queue, followers, picking).flatMap(qs -> qs.stream()).anyMatch(q -> q.connection().filter(k -> k == c).isPresent()); }
  private boolean step(){
    var q= queue.pollFirst();
    waiting = false;
    try{ refusing(() -> { story(q); return 0; }); }
    catch (Refused e){ refused(q, e); }
    q.connection().filter(c -> !kept(c)).ifPresent(Connection::close);
    return !waiting;
  }
  private void story(Queued q){
    var m= q.message();
    if (m.targets().stream().anyMatch(t -> t instanceof Target.Name)){ queue.addFirst(q.with(m.withTargets(this::full))); return; }
    switch (m.verb()){
      case EditMetadata -> editMetadataStory(q);
      case Metadata -> applied(q, projectsInfo.str());
      case Names -> applied(q, byBusy().str());
      case TerminatePath -> terminate(q);
      case Changes -> { followers.add(q); applied(q, ""); }
      case RefreshCache -> refreshCache(q);
      case Open -> open(q);
      case Quit -> quit(q);
      case Follow -> { checkFull(m.full()); followers.add(q); applied(q, ""); }
      case DeleteCache -> { deleteCache(m.full()); applied(q, ""); }
      case Packages -> { checkFull(m.full()); applied(q, world.packagesInfo(proj(m.full().path())).str()); }
      case PackageInfo -> applied(q, packageInfo(m.full(), m.words().getFirst()));
      case Compile -> { compile(m); applied(q, ""); }
      case Run -> { run(m); applied(q, ""); }
      default -> queue.addFirst(q.with(delegate(m)));
    }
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
    if (paths(projectsInfo).contains(tagged)){ return Message.editMetadata(projectsInfo); }
    var p= Info.map(Map.of("path", Info.msg(tagged), "kind", Info.msg("idle"), "mounts", Info.empty, "attenuators", Info.empty));
    return Message.editMetadata(Info.list(Stream.concat(projects().stream(), Stream.of(p)).toList()));
  }
  private Message registerZip(Path zip){
    check(Desk.zipProjectName(zip).isPresent(), "No fearless project is at the path "+Desk.tagged(zip)+".");
    var folder= Desk.folderOf(zip);
    check(!Files.exists(folder, LinkOption.NOFOLLOW_LINKS), "The zip file at the path "+Desk.tagged(zip)+" can not get a folder of its own: something is already at the path "+Desk.tagged(folder)+".");
    Fs.ofV(() -> Desk.moveInFolder(zip));
    return Message.of(Verb.Register, Desk.base16(folder));
  }
  private static boolean isProject(Info p){
    var typed= p.get("mounts").entries().entrySet().stream().allMatch(e -> Message.isTypeName(e.getKey()) && Message.isProjectName(e.getValue().text()))
      && p.get("attenuators").entries().entrySet().stream().allMatch(e -> Message.isTypeName(e.getKey()) && e.getValue().es().stream().allMatch(a -> Message.isTypeName(a.text())));
    var shaped= Set.of("path", "kind", "mounts", "attenuators").equals(p.entries().keySet()) && Stream.of("mounts", "attenuators").allMatch(k -> p.get(k) == Info.empty || p.get(k) instanceof Info.Mapping)
      && p.get("attenuators").entries().values().stream().allMatch(a -> a == Info.empty || a instanceof Info.Lst);
    return shaped && typed && Desk.canonical(pathOf(p)) && Set.of("idle", "code", "data").contains(p.get("kind").text());
  }
  private void editMetadataStory(Queued q){
    var before= projects();
    editMetadata(q.message().info(), t -> Desk.removeFearlessOut(Desk.path(t)));
    applied(q, "");
    reconcile(projects().stream().filter(p -> !before.contains(p)).toList(), () -> {});
  }
  void editMetadata(Info info, Consumer<String> registered){
    var invalid= "The new record of the registered projects is not valid";
    var es= info.es();
    check((info == Info.empty || info instanceof Info.Lst) && es.stream().allMatch(Manager::isProject), invalid+".");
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
    if (r != null){ ending.add(q); endAndWait(q, List.of(r)); return; }
    if (ending.remove(q)){ applied(q, ""); return; }
    var name= Optional.ofNullable(names.get(Desk.tagged(b))).filter(n -> runsMounting(n).findAny().isPresent());
    check(name.isPresent(), "The project at the path "+Desk.tagged(b)+" is not busy.");
    endMainsMounting(name.get());
    applied(q, "");
  }
  private void end(Running r){
    if (r.terminated){ return; }
    r.terminated = true;
    r.child.terminate();
  }
  private void endAndWait(Queued q, List<Running> rs){
    rs.forEach(this::end);
    queue.addFirst(q);
    waiting = true;
  }
  private void deleteCache(Target.Full t){
    checkNotBusy(t);
    check(runsMounting(t.name()).findAny().isEmpty(), "The project \""+t.name()+"\" is busy: a running main mounts it.");
    Desk.removeFearlessOut(Desk.path(t.path()));
  }
  private String packageInfo(Target.Full t, String pkg){
    checkFull(t);
    if (pkg.equals("base")){ return world.infoBase(); }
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
    var touched= longLived.entrySet().stream().filter(e -> !sameNames(next, e.getKey(), e.getValue())).map(Map.Entry::getValue).toList();
    if (!touched.isEmpty()){ endAndWait(q, touched); return; }
    names = next;
    applied(q, "");
  }
  private void quit(Queued q){
    if (!longLived.isEmpty()){ endAndWait(q, List.copyOf(longLived.values())); return; }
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
    var to= toFollowers(b, escaped(bytes));
    return () -> !r.terminated && to.stream().anyMatch(Connection::behind);
  }
  private void started(Base16 b, Running r){
    longLived.put(b, r);
    toFollowers(b, word(r.message.typed()+"\n"));
  }
  private void compile(Message m){
    checkNotBusy(m.full());
    var b= m.full().path();
    var r= new Running(m);
    r.child = world.startCompile(proj(b), bytes -> compileOutput(b, r, bytes), () -> compileEnded(b, r));
    started(b, r);
  }
  private BooleanSupplier compileOutput(Base16 b, Running r, byte[] bytes){
    if (r.terminated){ return () -> false; }
    if (r.output.size() == 0){ toFollowers(b, word("CompileError\n")); }
    r.output.writeBytes(bytes);
    return print(b, r, bytes);
  }
  private void compileEnded(Base16 b, Running r){
    longLived.remove(b);
    var p= proj(b);
    if (r.output.size() > 0){
      shown(() -> compileError(p.folder(), r));
      endMainsMounting(r.message.target().name());
    }
    toFollowers(b, word("Terminated\n"));
    if (r.output.size() == 0 && !r.terminated){ accepted(p); }
    drain();
  }
  private static void compileError(Path project, Running r){ compileResult(project, "CompileError\n"+r.output.toString(UTF_8)); }
  private static void compileResult(Path project, String result){ if (Files.isDirectory(project)){ Fs.writeUtf8(project.resolve(".fearless_out").resolve("last_compile_result.txt"), result); } }
  private static boolean associationFailed(Proj p){ return Desk.text(p.folder().resolve(".fearless_out").resolve("last_compile_result.txt")).filter(t -> t.startsWith("AssociationError\n")).isPresent(); }
  private void accepted(Proj p){
    shown(() -> {
      if (associationFailed(p)){ compileResult(p.folder(), "Accepted "+p.kind()); }
      world.chooseExtensions(p, projects().stream().map(Proj::new).toList());
      var shortcuts= world.shortcuts(p);
      reconcile(List.of(p.info()), () -> { if (!associationFailed(p)){ shortcuts.run(); } });
    });
  }
  private boolean shown(Runnable step){
    try{ return refusing(() -> { step.run(); return true; }); }
    catch (Refused e){ world.show(e.getMessage()); return false; }
  }
  private void runEnded(Base16 b){
    longLived.remove(b);
    toFollowers(b, word("Terminated\n"));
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
      r.child = world.startRun(p, main, mounts, m.path().map(Desk::path), bytes -> print(b, r, bytes), () -> runEnded(b));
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
  private static List<Proj> code(List<Info> projects){ return projects.stream().filter(p -> p.get("kind").text().equals("code")).map(Proj::new).toList(); }
  private void open(Queued q){
    var file= q.message().path().orElseThrow();
    var openers= openers(file);
    check(!openers.isEmpty(), "No main of a registered fearless project opens the file "+Desk.tagged(file)+".");
    if (openers.size() == 1){ queue.addFirst(q.with(openers.getFirst().message())); return; }
    world.pick(openers, o -> picked(q, o));
    picking.add(q);
  }
  private void picked(Queued q, Optional<Opener> o){
    picking.remove(q);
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
    return code(projects()).stream().filter(p -> names.containsKey(pathOf(p.info()))).flatMap(p -> world.claims(p, extension).stream().map(main -> opener(p, main, extension, file))).toList();
  }
  private Opener opener(Proj p, String main, String extension, Base16 file){
    var target= new Target.Full(names.get(pathOf(p.info())), Desk.base16(p.folder()));
    return new Opener(world.claimIconFile(p, main, extension), new Message(Verb.Run, List.of(target), Optional.of(file), List.of(main), Info.empty));
  }
  private List<Proj> claiming(List<Info> projects){ return code(projects).stream().filter(p -> !associationFailed(p)).toList(); }
  void reconcile(List<Info> asking, Runnable ended){ world.startReconcile(() -> { associate(asking); ended.run(); }); }
  private void associate(List<Info> asking){
    try{ refusing(() -> { associated(asking); return true; }); }
    catch (WrongExtension e){ associationFailed(asking, Optional.of(e.extension), e.getMessage()); }
    catch (Refused e){ associationFailed(asking, Optional.empty(), e.getMessage()); }
    catch (RuntimeException | Error e){ associationFailed(asking, Optional.empty(), UserError.crash(e)); }
  }
  private void associated(List<Info> asking){
    var icons= new TreeMap<String,Path>(Map.of("fearless", world.assetFile("base.IconsFearless")));
    world.iconLines(claiming(projects())).forEach((e, files) -> icons.put(e, files.size() == 1 ? files.getFirst() : world.assetFile("base.IconsConflict")));
    world.associate(icons, Set.copyOf(world.iconLines(claiming(registered(asking))).keySet()), () -> { if (!quit){ reconcile(asking, () -> {}); } });
  }
  private List<Info> registered(List<Info> asking){ return asking.stream().filter(projects()::contains).toList(); }
  private void associationFailed(List<Info> asking, Optional<String> extension, String problem){
    var blamed= extension.map(e -> claiming(projects()).stream().filter(p -> !world.claims(p, e).isEmpty()).toList()).orElseGet(() -> registered(asking).stream().map(Proj::new).toList());
    if (blamed.isEmpty()){ world.show(problem); return; }
    var text= blamed.stream().map(p -> "The project at the path\n"+Desk.tagged(p.folder())+"\nis not compiled"+extension.map(e -> ", because of "+world.claimText(p, e)).orElse("")+".\n").collect(Collectors.joining())+problem;
    blamed.forEach(p -> compileResult(p.folder(), "AssociationError\n"+text));
    world.show(text);
    associate(asking.stream().filter(i -> !blamed.contains(new Proj(i))).toList());
  }
}
