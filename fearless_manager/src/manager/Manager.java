package manager;

import static java.nio.charset.StandardCharsets.UTF_8;
import static manager.Refused.check;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import manager.Message.Base16;
import manager.Message.Target;
import manager.Message.Verb;
import manager.World.Proj;
import tools.Fs;

/// The Stories of the design FearlessManager. Every method runs on one thread; an event from outside ends with drain().
public final class Manager{
  public interface Connection{
    void send(byte[] bytes);
    void close();
  }
  record Queued(Message message, Optional<Connection> connection){}
  private static final class Running{
    final Message message;
    final ByteArrayOutputStream output= new ByteArrayOutputStream();
    World.Child child;
    boolean terminated= false;
    Running(Message message){ this.message= message; }
  }
  final World world;
  final Path folder;
  final Runnable onQuit;
  Info projectsInfo= Info.empty;
  TreeMap<String,String> names= new TreeMap<>();
  final ArrayDeque<Queued> queue= new ArrayDeque<>();
  final ArrayList<Queued> followers= new ArrayList<>();
  final LinkedHashMap<Base16,Running> longLived= new LinkedHashMap<>();
  private List<Object> told= List.of(Info.empty, Map.of());
  boolean quit= false;
  private boolean waiting= false;
  private Queued ending;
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
  private List<Info> projects(){ return projectsInfo.es(); }
  private static String pathOf(Info project){ return project.get("path").text(); }
  private static Set<String> paths(Info projects){ return projects.es().stream().map(Manager::pathOf).collect(Collectors.toSet()); }
  private Optional<Info> get(Base16 b){ return projects().stream().filter(p -> Desk.base16(pathOf(p)).equals(b)).findFirst(); }
  private Proj proj(Base16 b){ return new Proj(Desk.path(b), get(b).orElseThrow()); }
  private static Optional<Base16> base16Of(Map<String,String> names, String name){
    return names.entrySet().stream().filter(e -> e.getValue().equals(name)).findFirst().map(e -> Desk.base16(e.getKey()));
  }
  private Info replaced(Info old, Info project){ return Info.list(projects().stream().map(p -> p == old ? project : p).toList()); }
  void queued(Message... ms){ for (var i= ms.length-1; i >= 0; i -= 1){ queue.addFirst(new Queued(ms[i], Optional.empty())); } }
  private List<String> mounted(Info project){ return project.get("mounts").entries().values().stream().map(Info::text).toList(); }
  private boolean isRun(Running r){ return r.message.verb() == Verb.Run; }
  private Stream<Base16> runsMounting(String name){
    return longLived.entrySet().stream().filter(e -> isRun(e.getValue()) && mounted(get(e.getKey()).orElseThrow()).contains(name)).map(Map.Entry::getKey);
  }
  private Stream<Base16> runsMounting(Base16 b){ return Optional.ofNullable(names.get(Desk.tagged(b))).stream().flatMap(this::runsMounting); }
  private Set<String> mountedNames(){
    return longLived.entrySet().stream().filter(e -> isRun(e.getValue())).flatMap(e -> mounted(get(e.getKey()).orElseThrow()).stream()).collect(Collectors.toSet());
  }
  void removeCaches(){ paths(projectsInfo).forEach(t -> Desk.removeFearlessOut(Desk.path(t))); }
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
  public void closed(Connection c){
    followers.removeIf(f -> f.connection().orElseThrow() == c);
    c.close();
    drain();
  }
  public void drain(){
    while (!quit && !queue.isEmpty() && step()){ afterStory(); }
    afterStory();
  }
  private void afterStory(){
    var now= List.<Object>of(projectsInfo, Map.copyOf(names));
    if (now.equals(told)){ return; }
    told = now;
    followers.stream().filter(f -> f.message().verb() == Verb.Changes).forEach(f -> f.connection().orElseThrow().send(word("Changed\n")));
  }
  private boolean kept(Connection c){ return Stream.concat(queue.stream(), followers.stream()).anyMatch(q -> q.connection().filter(k -> k == c).isPresent()); }
  /// false when the Story of the first Message waits for a child process that has not ended: that Story put its Message back
  private boolean step(){
    var q= queue.pollFirst();
    waiting = false;
    try{ story(q); }
    catch (Refused e){ refused(q.connection(), e); }
    q.connection().filter(c -> !kept(c)).ifPresent(Connection::close);
    return !waiting;
  }
  private void story(Queued q){
    var m= q.message();
    var full= m.targets().stream().allMatch(t -> t instanceof Target.Full);
    switch (m.verb()){
      case EditMetadata -> editMetadataStory(q);
      case Metadata -> applied(q, projectsInfo.str());
      case Names -> applied(q, byBusy().str());
      case TerminatePath -> terminate(q);
      case Changes -> { followers.add(q); applied(q, ""); }
      case RefreshCache -> refreshCache(q);
      case Openers -> applied(q, openers(m.path().orElseThrow()).str());
      case Extensions -> applied(q, extensions().str());
      case Quit -> quit(q);
      case Follow, DeleteCache, Packages, PackageInfo, Compile, Run -> { if (full){ direct(q); } else { delegated(q); } }
      default -> delegated(q);
    }
  }
  private void delegated(Queued q){ queue.addFirst(new Queued(delegate(q.message()), q.connection())); }
  private void direct(Queued q){
    var m= q.message();
    var t= m.full();
    switch (m.verb()){
      case Follow -> { checkFull(t); followers.add(q); applied(q, ""); }
      case DeleteCache -> { deleteCache(t); applied(q, ""); }
      case Packages -> { checkFull(t); applied(q, world.packagesInfo(proj(t.path())).str()); }
      case PackageInfo -> applied(q, packageInfo(t, m.words().getFirst()));
      case Compile -> { compile(t, m); applied(q, ""); }
      case Run -> { run(m); applied(q, ""); }
      default -> throw new AssertionError(m.verb());
    }
  }
  private Info byBusy(){
    var busy= new TreeMap<String,Info>();
    var available= new TreeMap<String,Info>();
    var mountedNames= mountedNames();
    names.forEach((tagged, name) -> (longLived.containsKey(Desk.base16(tagged)) || mountedNames.contains(name) ? busy : available).put(name, Info.msg(tagged)));
    return Info.map(Map.of("busy", Info.map(busy), "available", Info.map(available)));
  }
  private void checkFull(Target.Full t){
    check(get(t.path()).isPresent(), "No registered project is at the path "+Desk.tagged(t.path())+".");
    var current= Desk.projectName(Desk.path(t.path())).filter(t.name()::equals).isPresent() && base16Of(names, t.name()).filter(t.path()::equals).isPresent();
    if (current){ return; }
    queued(Message.of(Verb.RefreshCache));
    throw new Refused("The name \""+t.name()+"\" is not the name of the project at the path "+Desk.tagged(t.path())+".");
  }
  private void checkNotBusy(Target.Full t){
    checkFull(t);
    checkNotBusy("The project \""+t.name()+"\"", t.path());
  }
  private void checkNotBusy(String project, Base16 b){
    var r= longLived.get(b);
    if (r != null){ throw new Refused(project+" is busy: "+(isRun(r) ? "the main \""+r.message.words().getFirst()+"\" is running." : "a compile is running.")); }
  }
  private Refused noName(String name){
    queued(Message.of(Verb.RefreshCache));
    return new Refused("The name \""+name+"\" is not the name of any registered project.");
  }
  private Target full(Target t){
    if (t instanceof Target.Full){ return t; }
    return new Target.Full(t.name(), base16Of(names, t.name()).orElseThrow(() -> noName(t.name())));
  }
  private Message delegate(Message m){
    if (m.targets().stream().anyMatch(t -> t instanceof Target.Name)){ return m.withTargets(this::full); }
    return switch (m.verb()){
      case EditMetadataFile -> Message.editMetadata(Desk.text(Desk.path(m.path().orElseThrow())).flatMap(Info::parse)
        .orElseThrow(() -> new Refused("The file at "+Desk.tagged(m.path().orElseThrow())+" does not hold an Info.")));
      case Register -> Message.editMetadata(register(Desk.tagged(m.path().orElseThrow())));
      case ForgetPath -> forget(existing(m.path().orElseThrow()));
      case Forget -> checked(m.full(), Message.of(Verb.ForgetPath, m.full().path()));
      case Terminate -> checked(m.full(), Message.of(Verb.TerminatePath, m.full().path()));
      case Kind -> edited(m, p -> p.with("kind", Info.msg(m.words().getFirst())));
      case Mount -> mount(m);
      case Unmount -> edited(m, p -> p.with("mounts", p.get("mounts").without(m.words().getFirst())));
      case Attenuate -> edited(m, p -> p.with("attenuators", attenuators(p.get("attenuators"), m.words())));
      default -> throw new AssertionError(m.verb());
    };
  }
  private Message checked(Target.Full t, Message res){
    checkFull(t);
    return res;
  }
  private Message forget(Info gone){ return Message.editMetadata(Info.list(projects().stream().filter(p -> p != gone).toList())); }
  private Message mount(Message m){
    checkFull(m.full());
    checkFull((Target.Full)m.targets().get(1));
    return edited(m, p -> p.with("mounts", p.get("mounts").with(m.words().getFirst(), Info.msg(m.targets().get(1).name()))));
  }
  private static Info attenuators(Info old, List<String> words){
    if (words.size() == 1){ return old.without(words.getFirst()); }
    return old.with(words.getFirst(), Info.list(words.stream().skip(1).map(Info::msg).toList()));
  }
  private Info existing(Base16 b){
    return get(b).orElseThrow(() -> new Refused("No registered project is at the path "+Desk.tagged(b)+"."));
  }
  private Message edited(Message m, java.util.function.UnaryOperator<Info> f){
    checkFull(m.full());
    var p= get(m.full().path()).orElseThrow();
    return Message.editMetadata(replaced(p, f.apply(p)));
  }
  private Info register(String tagged){
    if (paths(projectsInfo).contains(tagged)){ return projectsInfo; }
    var p= Info.map(Map.of("path", Info.msg(tagged), "kind", Info.msg("idle"), "mounts", Info.empty, "attenuators", Info.empty));
    return Info.list(Stream.concat(projects().stream(), Stream.of(p)).toList());
  }
  private static final Set<String> keys= Set.of("path", "kind", "mounts", "attenuators");
  private static boolean isProject(Info p){
    var typed= p.get("mounts").entries().entrySet().stream().allMatch(e -> Message.isTypeName(e.getKey()) && Message.isProjectName(e.getValue().text()))
      && p.get("attenuators").entries().entrySet().stream().allMatch(e -> Message.isTypeName(e.getKey()) && e.getValue().es().stream().allMatch(a -> Message.isTypeName(a.text())));
    var shaped= keys.containsAll(p.entries().keySet()) && Stream.of("mounts", "attenuators").allMatch(k -> p.get(k) == Info.empty || p.get(k) instanceof Info.Mapping)
      && p.get("attenuators").entries().values().stream().allMatch(a -> a == Info.empty || a instanceof Info.Lst);
    return shaped && typed && Desk.canonical(pathOf(p)) && Set.of("idle", "code", "data").contains(p.get("kind").text());
  }
  private static Info normal(Info project){
    var res= project;
    for (var k : keys){ res = res.with(k, res.get(k)); }
    return res;
  }
  private void editMetadataStory(Queued q){
    var old= paths(projectsInfo);
    editMetadata(q.message().info());
    paths(projectsInfo).stream().filter(t -> !old.contains(t)).forEach(t -> Desk.removeFearlessOut(Desk.path(t)));
    applied(q, "");
    if (!paths(projectsInfo).containsAll(old)){ world.startReconcile(); }
  }
  void editMetadata(Info info){
    var invalid= "The new record of the registered projects is not valid";
    var es= info.es();
    check((info == Info.empty || info instanceof Info.Lst) && es.stream().allMatch(Manager::isProject), invalid+".");
    check(paths(info).size() == es.size(), invalid+": two projects have the same path.");
    var next= Info.list(es.stream().map(Manager::normal).toList());
    var old= paths(projectsInfo);
    var newNames= new TreeMap<String,String>();
    for (var t : paths(next)){
      var name= old.contains(t) ? Optional.ofNullable(names.get(t)) : Desk.projectName(Desk.path(t));
      name.ifPresent(n -> newNames.put(t, n));
    }
    if (Set.copyOf(newNames.values()).size() != newNames.size()){
      queued(Message.of(Verb.RefreshCache));
      throw new Refused(invalid+": two projects have the same name.");
    }
    longLived.forEach((b, r) -> check(sameProjects(next, b, r), touched(r)));
    for (var t : paths(next)){ if (!old.contains(t)){ consistent(t, newNames, next, folder); } }
    names = newNames;
    projectsInfo = next;
    Fs.writeUtf8(folder.resolve("projects.info"), next.str());
  }
  private String touched(Running r){
    var name= r.message.target().name();
    return isRun(r) ? "The change touches a project used by the running main \""+r.message.words().getFirst()+"\" of the project \""+name+"\"." : "The change touches the project \""+name+"\", which is compiling.";
  }
  private boolean sameProject(Info next, Base16 b){ return get(b).filter(next.es()::contains).isPresent(); }
  private boolean sameProjects(Info next, Base16 b, Running r){
    if (!sameProject(next, b)){ return false; }
    return !isRun(r) || mounted(get(b).orElseThrow()).stream().allMatch(n -> base16Of(names, n).filter(m -> sameProject(next, m)).isPresent());
  }
  private static void consistent(String tagged, Map<String,String> names, Info next, Path managerFolder){
    var path= Desk.path(tagged);
    check(names.containsKey(tagged) && Files.isDirectory(path) && !Desk.sameOrInside(path, managerFolder), "No fearless project is at the path "+tagged+".");
    var others= paths(next).stream().filter(t -> !t.equals(tagged)).map(Desk::path);
    check(others.noneMatch(o -> Desk.sameOrInside(path, o) || Desk.sameOrInside(o, path)), "The path "+tagged+" is the path of a registered project, or is inside one, or holds one.");
    check(Desk.folderTimeChanges(path), "At the path "+tagged+" the time of a folder does not change when a file is added to that folder.");
  }
  private void terminate(Queued q){
    var b= q.message().path().orElseThrow();
    var r= longLived.get(b);
    if (r != null){ ending = q; endAndWait(q, List.of(r)); return; }
    if (q == ending){ applied(q, ""); return; }
    var runs= runsMounting(b).map(m -> Message.of(Verb.TerminatePath, m)).toArray(Message[]::new);
    check(runs.length > 0, "The project at the path "+Desk.tagged(b)+" is not busy.");
    queued(runs);
    applied(q, "");
  }
  private void end(Running r){
    if (r.terminated){ return; }
    r.terminated = true;
    r.child.terminate();
  }
  /// The Story waits until each of those child processes has ended: the Message of the Story goes back first in the queue.
  private void endAndWait(Queued q, List<Running> rs){
    rs.forEach(this::end);
    queue.addFirst(q);
    waiting = true;
  }
  private void deleteCache(Target.Full t){
    checkNotBusy(t);
    check(!mountedNames().contains(t.name()), "The project \""+t.name()+"\" is busy: a running main mounts it.");
    Desk.removeFearlessOut(Desk.path(t.path()));
  }
  private String packageInfo(Target.Full t, String pkg){
    checkFull(t);
    if (pkg.equals("base")){ return world.infoBase(); }
    return world.info(proj(t.path()), pkg).orElseThrow(() -> new Refused("The package \""+pkg+"\" of the project \""+t.name()+"\" has no info file."));
  }
  private TreeMap<String,String> deskNames(){
    var all= paths(projectsInfo).stream().collect(Collectors.toMap(t -> t, t -> Desk.projectName(Desk.path(t))));
    var res= new TreeMap<String,String>();
    all.forEach((t, n) -> n.filter(name -> all.values().stream().filter(o -> o.equals(n)).count() == 1).ifPresent(name -> res.put(t, name)));
    return res;
  }
  private boolean sameNames(Map<String,String> next, Base16 b, Running r){
    if (base16Of(next, r.message.target().name()).filter(b::equals).isEmpty()){ return false; }
    return !isRun(r) || mounted(get(b).orElseThrow()).stream().allMatch(n -> base16Of(next, n).equals(base16Of(names, n)));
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
    onQuit.run();
    var quitting= new Refused("The Fearless manager is quitting.");
    queue.forEach(w -> refusedAndClosed(w, quitting));
    queue.clear();
    applied(q, "");
    quit = true;
  }
  private static void refusedAndClosed(Queued w, Refused e){
    refused(w.connection(), e);
    w.connection().ifPresent(Connection::close);
  }
  private void toFollowers(Base16 b, byte[] bytes){
    followers.stream().filter(f -> f.message().verb() == Verb.Follow && f.message().full().path().equals(b)).forEach(f -> f.connection().orElseThrow().send(bytes));
  }
  private void started(Base16 b, Running r){
    longLived.put(b, r);
    toFollowers(b, word(r.message.typed()+"\n"));
  }
  private void compile(Target.Full t, Message m){
    checkNotBusy(t);
    var b= t.path();
    var r= new Running(m);
    r.child = world.startCompile(proj(b), bytes -> compileOutput(b, r, bytes), () -> compileEnded(b, r));
    started(b, r);
  }
  private void compileOutput(Base16 b, Running r, byte[] bytes){
    if (r.terminated){ return; }
    if (r.output.size() == 0){ toFollowers(b, word("CompileError\n")); }
    r.output.writeBytes(bytes);
    toFollowers(b, escaped(bytes));
  }
  private void compileEnded(Base16 b, Running r){
    longLived.remove(b, r);
    var p= proj(b);
    if (r.output.size() > 0){
      var out= p.folder().resolve(".fearless_out");
      Fs.ensureDir(out);
      Fs.writeUtf8(out.resolve("last_compile_result.txt"), "CompileError\n"+r.output.toString(UTF_8));
      queued(runsMounting(r.message.target().name()).map(m -> Message.of(Verb.TerminatePath, m)).toArray(Message[]::new));
    }
    toFollowers(b, word("Terminated\n"));
    if (r.output.size() == 0 && !r.terminated){ accepted(p); }
    drain();
  }
  /// An error of these lines ends the Story of the compile, and nobody asked for an answer.
  private void accepted(Proj p){
    try{
      world.chooseExtensions(p, projects().stream().map(i -> new Proj(Desk.path(pathOf(i)), i)).toList());
      world.createShortcuts(p);
      world.startReconcile();
    }
    catch (Refused _){}
  }
  private void runEnded(Base16 b, Running r){
    longLived.remove(b, r);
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
    world.checkCanRun(p, main);
    var mounts= new TreeMap<String,Path>();
    p.mounts().entries().forEach((type, name) -> mounts.put(type, Desk.path(checkMounted(name.text()))));
    for (var name : mounted(p.info())){ compileMounted(name); }
    var r= new Running(m);
    r.child = world.startRun(p, main, mounts, m.path().map(Desk::path), bytes -> toFollowers(b, escaped(bytes)), () -> runEnded(b, r));
    started(b, r);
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
      queued(runsMounting(name).map(m -> Message.of(Verb.TerminatePath, m)).toArray(Message[]::new));
      throw e;
    }
  }
  private Stream<Proj> code(){ return projects().stream().filter(p -> p.get("kind").text().equals("code")).map(p -> new Proj(Desk.path(pathOf(p)), p)); }
  private Info openers(Base16 file){
    var name= Optional.ofNullable(Desk.path(file).getFileName()).map(Path::toString).orElse("");
    var extension= name.substring(name.lastIndexOf('.')+1);
    if (!name.contains(".") || !extension.matches("[a-z0-9]{1,16}")){ return Info.empty; }
    return Info.list(code().filter(p -> names.containsKey(pathOf(p.info()))).flatMap(p -> world.claims(p, extension).stream().map(main -> opener(p, main, extension, file))).toList());
  }
  private Info opener(Proj p, String main, String extension, Base16 file){
    var run= new Message(Verb.Run, List.of(new Target.Full(names.get(pathOf(p.info())), Desk.base16(p.folder()))), Optional.of(file), List.of(main), Info.empty);
    return Info.map(Map.of("icon", Info.msg(Desk.base16(world.claimIconFile(p, main, extension)).typed()), "message", Info.msg(run.typed())));
  }
  private Info extensions(){
    var lines= world.iconLines(code().toList());
    var conflict= Desk.base16(world.assetFile("base.IconsConflict")).typed();
    var numbered= IntStream.range(0, 1000).mapToObj("%03d"::formatted).flatMap(n -> Stream.of("fapp"+n, "ffile"+n));
    var claimed= code().flatMap(p -> world.claimedExtensions(p).stream());
    var res= new TreeMap<String,Info>();
    Stream.of(claimed, Stream.of("fearless"), numbered).flatMap(s -> s).forEach(e -> res.put(e, Info.msg(Optional.ofNullable(lines.get(e)).filter(l -> l.size() == 1).map(l -> Desk.base16(l.getFirst()).typed()).orElse(conflict))));
    return Info.map(res);
  }
}
