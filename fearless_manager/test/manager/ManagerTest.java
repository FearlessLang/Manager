package manager;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import manager.Reconciliator.WrongExtension;
import tools.Fs;
import utils.Err;

class ManagerTest{
  static{ Err.setUp(org.opentest4j.AssertionFailedError.class, org.junit.jupiter.api.Assertions::assertEquals, org.junit.jupiter.api.Assertions::assertTrue); }
  static final class Conn implements Manager.Connection{
    final ByteArrayOutputStream bytes= new ByteArrayOutputStream();
    boolean closed= false;
    public void send(byte[] b){ assertFalse(closed); bytes.writeBytes(b); }
    public void close(){ closed = true; }
    public boolean behind(){ return false; }
    String text(){
      var s= bytes.toString(UTF_8);
      var res= new StringBuilder();
      for (var i= 0; i < s.length(); i += 1){
        if (s.charAt(i) != 0){ res.append(s.charAt(i)); continue; }
        if (s.charAt(i+1) == 0){ res.append("<0>"); i += 1; continue; }
        var end= s.indexOf(0, i+1);
        res.append('#').append(s, i+1, end).append('#');
        i = end;
      }
      return res.toString();
    }
    void is(String expected){ Err.strCmp(expected, text()); }
  }
  static final class Started implements World.Child{
    final String what;
    final World.Output output;
    final Runnable ended;
    boolean terminated= false;
    final List<Path> inputs= new ArrayList<>();
    Started(String what, World.Output output, Runnable ended){ this.what= what; this.output= output; this.ended= ended; }
    public void terminate(){ terminated = true; }
    public void input(Path file){ inputs.add(file); }
    BooleanSupplier prints(String text){ return output.print(text.getBytes(UTF_8)); }
  }
  final class Fake implements World{
    final List<Started> started= new ArrayList<>();
    final List<String> calls= new ArrayList<>();
    Optional<Refused> compileFails= Optional.empty();
    public void locked(Collection<Path> projects, Runnable body){
      calls.add("lock "+projects.stream().map(Path::getFileName).sorted().toList());
      try{ body.run(); }
      finally{ calls.add("unlock"); }
    }
    public void compile(Proj p){ calls.add("compile "+p.folder().getFileName()); compileFails.ifPresent(e -> { throw e; }); }
    public Child startCompile(Proj p, World.Output output, Runnable ended){ return add(new Started("compile "+p.folder().getFileName(), output, ended)); }
    public Child startRun(Proj p, String main, Map<String,Path> mounted, Optional<Path> input, World.Output output, Runnable ended){
      calls.add("run "+main);
      return add(new Started("run "+main+" "+mounted.keySet()+" "+input.map(Path::getFileName), output, ended));
    }
    Started add(Started s){ started.add(s); return s; }
    public void checkCanRun(String name, Proj p, String main){ Refused.check(p.kind().equals("code"), "not code"); }
    Optional<RuntimeException> iconsFail= Optional.empty();
    public Info packagesInfo(Proj p){ return Info.map(Map.of("state", Info.msg("notCompiled"))); }
    public Optional<String> info(Proj p, String pkg){ return Optional.ofNullable(Map.of("app", "{\"mains\":null}", "base", "{\"base\":null}").get(pkg)); }
    List<String> mains= List.of("hello.Open");
    List<Path> icons= List.of(root.resolve("icon.png"));
    final List<String> shown= new ArrayList<>();
    Runnable open;
    Runnable quit;
    final List<Opener> offered= new ArrayList<>();
    Consumer<Optional<Opener>> picked;
    List<String> claiming= List.of();
    public List<Claim> claims(Proj p){
      iconsFail.ifPresent(e -> { throw e; });
      var name= p.folder().getFileName().toString();
      if (!claiming.isEmpty() && !claiming.contains(name)){ return List.of(); }
      return mains.stream().flatMap(main -> icons.stream().map(i -> new Claim(main, "txt", "the claim of "+name+" on txt", i))).toList();
    }
    public Path assetFile(String type){ return root.resolve(type+".png"); }
    public void chooseExtensions(Proj p, List<Proj> all){ calls.add("chooseExtensions "+p.folder().getFileName()); }
    public void shortcuts(Proj p){ calls.add("createShortcuts "+p.folder().getFileName()); }
    Runnable again;
    boolean reconcilesWait= false;
    final ArrayDeque<Runnable> waiting= new ArrayDeque<>();
    final ArrayDeque<RuntimeException> fails= new ArrayDeque<>();
    public void startReconcile(Runnable reconcile){
      waiting.add(reconcile);
      if (!reconcilesWait){ reconciles(); }
    }
    void reconciles(){ while (!waiting.isEmpty()){ waiting.removeFirst().run(); } }
    public void associate(Map<String,Path> icons, Set<String> asked, Runnable again){
      this.again = again;
      calls.add("reconcile "+icons.entrySet().stream().sorted(Map.Entry.comparingByKey()).map(e -> e.getKey()+"="+e.getValue().getFileName()).toList()+" asks "+asked);
      if (!fails.isEmpty()){ throw fails.removeFirst(); }
    }
    Runnable ending= () -> {};
    public void endReconciles(){ calls.add("endReconciles"); ending.run(); }
    public void show(String error){ shown.add(error); }
    public void tray(Runnable open, Runnable quit){ this.open = open; this.quit = quit; }
    boolean noScreen= false;
    public void pick(List<Opener> openers, Consumer<Optional<Opener>> picked){ Refused.check(!noScreen, "no screen"); offered.addAll(openers); this.picked = picked; }
  }
  @TempDir Path root;
  Fake world;
  Manager m;
  boolean quit= false;
  @BeforeEach void setUp() throws IOException{
    world = new Fake();
    Files.createDirectories(root.resolve("manager"));
    m = new Manager(world, root.resolve("manager"), () -> quit = true);
  }
  Path project(String name) throws IOException{
    var folder= Files.createDirectories(root.resolve(name));
    Files.writeString(folder.resolve(name+".fearless"), "\n");
    return folder;
  }
  static String b16(Path p){ return Desk.base16(p).typed(); }
  Conn send(String text){
    var c= new Conn();
    m.receive(text, c);
    return c;
  }
  void applied(String text){ send(text).is("#Applied\n#"); }
  Path registered(String name, String kind) throws IOException{
    var p= project(name);
    applied("Register "+b16(p));
    applied("Kind Name("+name+") "+kind);
    return p;
  }
  @Test void notAMessageIsRefused(){
    var c= send("Hello");
    c.is("#Refused\n#The text sent to the Fearless manager is not a Message.\nA path in a Message is absolute, and no name in the path is empty, \".\" or \"..\".");
    assertTrue(c.closed);
  }
  @Test void registerThenMetadataAndNames() throws IOException{
    var p= project("hello");
    var c= send("Register "+b16(p));
    c.is("#Applied\n#");
    assertTrue(c.closed);
    var path= Info.msg(Desk.tagged(p)).str();
    var metadata= "[{\"attenuators\":null,\"kind\":\"idle\",\"mounts\":null,\"path\":"+path+"}]";
    send("Metadata").is("#Applied\n#"+metadata);
    send("Names").is("#Applied\n#{\"available\":{\"hello\":"+path+"},\"busy\":null}");
    assertEquals(metadata, Files.readString(root.resolve("manager").resolve("projects.info")));
    applied("Register "+b16(p));
  }
  @Test void theOpenOfAProjectWhoseFolderCameBackGivesItsNameBack() throws IOException{
    var p= registered("hello", "code");
    var away= Files.move(p, root.resolve("away"));
    send("Compile Name(hello)").is("#Refused\n#The name \"hello\" is not the name of the project at the path [###]");
    send("Names").is("#Applied\n#{\"available\":null,\"busy\":null}");
    Files.move(away, p);
    applied("Open "+b16(p.resolve("hello.fearless")));
    send("Names").is("#Applied\n#{\"available\":{\"hello\":[###]},\"busy\":null}");
  }
  @Test void theOpenOfAFileAfterTheFolderCameBackRunsTheMainAlsoAfterARefusedOpen() throws IOException{
    var p= registered("hello", "code");
    var away= Files.move(p, root.resolve("away"));
    world.claiming = List.of("away");
    send("Open "+b16(root.resolve("a.txt"))).is("#Refused\n#No main of a registered fearless project opens the file [###].");
    Files.move(away, p);
    world.claiming = List.of();
    applied("Open "+b16(root.resolve("a.txt")));
  }
  @Test void theSecondOpenOfAFileRunsTheMainOfAProjectWhoseFolderCameBack() throws IOException{
    var p= registered("hello", "code");
    var away= Files.move(p, root.resolve("away"));
    applied("RefreshCache");
    send("Open "+b16(root.resolve("a.txt"))).is("#Refused\n#No main of a registered fearless project opens the file [###].");
    Files.move(away, p);
    send("Open "+b16(root.resolve("a.txt")));
    applied("Open "+b16(root.resolve("a.txt")));
    assertEquals(List.of("run hello.Open [] Optional[a.txt]"), world.started.stream().map(s -> s.what).toList());
  }
  @Test void registerRefusals() throws IOException{
    var plain= Files.createDirectories(root.resolve("plain"));
    send("Register "+b16(plain)).is("#Refused\n#No fearless project is at the path [###]");
    var outer= project("outer");
    applied("Register "+b16(outer));
    var inner= Files.createDirectories(outer.resolve("inner"));
    Files.writeString(inner.resolve("inner.fearless"), "\n");
    send("Register "+b16(inner)).is("#Refused\n#The path [###] is the path of a registered project, or is inside one, or holds one.");
    send("Metadata").is("#Applied\n#[{[###]}]");
  }
  static Path zip(Path file, String... names) throws IOException{
    Files.createDirectories(file.getParent());
    try (var out= new ZipOutputStream(Files.newOutputStream(file))){
      for (var n : names){ out.putNextEntry(new ZipEntry(n)); out.write('\n'); out.closeEntry(); }
    }
    return file;
  }
  static List<String> inside(Path folder) throws IOException{
    try (var s= Files.walk(folder)){ return s.filter(p -> !p.equals(folder)).map(p -> folder.relativize(p).toString().replace('\\', '/')).sorted().toList(); }
  }
  @Test void registerOfAZipPutsThatZipInAFolderOfItsOwn() throws IOException{
    var downloads= root.resolve("downloads");
    var zip= zip(downloads.resolve("My App (1).zip"), ".git/HEAD", "hello.fearless", "_hello/a.fear", "_hello/other.fearless");
    applied("Register "+b16(zip));
    assertEquals(List.of("My App (1)", "My App (1)/My App (1).zip"), inside(downloads));
    var folder= downloads.resolve("My App (1)");
    send("Names").is("#Applied\n#{\"available\":{\"hello\":"+Info.msg(Desk.tagged(folder)).str()+"},\"busy\":null}");
    applied("Register "+b16(folder));
    applied("Kind Name(hello) code");
  }
  @Test void registerOfAZipThatIsRefusedDoesNotMoveThatZip() throws IOException{
    var downloads= root.resolve("downloads");
    zip(downloads.resolve("library.zip"), "_kit/a.fear");
    zip(downloads.resolve("deep.zip"), "hello/hello.fearless");
    zip(downloads.resolve("two.zip"), "a.fearless", "b.fearless");
    zip(downloads.resolve(".hidden.zip"), "hello.fearless");
    zip(downloads.resolve("hello.txt"), "hello.fearless");
    for (var n : List.of("library.zip", "deep.zip", "two.zip", ".hidden.zip", "hello.txt")){
      send("Register "+b16(downloads.resolve(n))).is("#Refused\n#No fearless project is at the path [###]"+n+"[###].");
    }
    assertEquals(List.of(".hidden.zip", "deep.zip", "hello.txt", "library.zip", "two.zip"), inside(downloads));
    Files.writeString(downloads.resolve("text.zip"), "not a zip\n");
    send("Register "+b16(downloads.resolve("text.zip"))).is("#Refused\n#The zip file at the path [###]text.zip[###] can not be read: [###]");
    assertTrue(Files.exists(downloads.resolve("text.zip")));
    var hello= zip(downloads.resolve("hello.zip"), "hello.fearless");
    Files.createDirectory(downloads.resolve("hello"));
    send("Register "+b16(hello)).is("#Refused\n#The zip file at the path [###]hello.zip[###] can not get a folder of its own: something is already at the path [###]hello[###].");
    assertEquals(List.of(), inside(downloads.resolve("hello")));
    assertTrue(Files.exists(hello));
    if (Fs.isWindows()){
      for (var n : List.of("a .zip", "a..zip")){ send("Register "+b16(zip(downloads.resolve(n), "hello.fearless"))).is("#Refused\n#The zip file at the path [###] can not get a folder of its own: on Windows, the name of a folder does not end with a space or with a dot."); }
    }
    send("Metadata").is("#Applied\n#null");
  }
  @Test void aZipWhoseNameIsTakenByARegisteredProjectStaysWhereItIs() throws IOException{
    registered("hello", "code");
    var downloads= root.resolve("downloads");
    var zip= zip(downloads.resolve("hello_2.zip"), "hello.fearless", "_hello/a.fear");
    send("Register "+b16(zip)).is("#Refused\n#The zip file at the path [###] is not registered: a registered project already has the name \"hello\".");
    assertEquals(List.of("hello_2.zip"), inside(downloads));
  }
  @Test void aZipInsideARegisteredProjectStaysWhereItIs() throws IOException{
    registered("hello", "code");
    var zip= zip(root.resolve("hello").resolve("other.zip"), "other.fearless", "_other/a.fear");
    var before= inside(root.resolve("hello"));
    send("Register "+b16(zip)).is("#Refused\n#The zip file at the path [###] is not registered: that zip file is inside a registered project or inside the folder of the manager.");
    assertEquals(before, inside(root.resolve("hello")));
  }
  @Test void aRegisterOfTheZipOfARegisteredProjectLeavesThatProjectAsItIs() throws IOException{
    var downloads= root.resolve("downloads");
    applied("Register "+b16(zip(downloads.resolve("app.zip"), "hello.fearless", "_hello/a.fear")));
    send("Register "+b16(downloads.resolve("app").resolve("app.zip")));
    assertEquals(List.of("app", "app/app.zip"), inside(downloads));
    applied("Kind Name(hello) code");
  }
  @Test void aFolderThatHoldsOnlyAZipHasTheNameThatThatZipGives() throws IOException{
    var folder= root.resolve("any");
    zip(folder.resolve("x.zip"), "hello.fearless", "_hello/a.fear");
    Files.createDirectories(folder.resolve(".out").resolve("logs"));
    Files.writeString(folder.resolve(".DS_Store"), "");
    assertEquals(Optional.of("hello"), Desk.projectName(folder));
    Files.writeString(folder.resolve("notes.txt"), "");
    assertEquals(Optional.empty(), Desk.projectName(folder));
    Files.move(folder.resolve("notes.txt"), folder.resolve("other.fearless"));
    assertEquals(Optional.of("other"), Desk.projectName(folder));
  }
  @Test void aZipThatGivesNoNameMakesNoProject() throws IOException{
    zip(root.resolve("a").resolve("library.zip"), "_kit/a.fear");
    zip(root.resolve("b").resolve("deep.zip"), "hello/hello.fearless");
    zip(root.resolve("c").resolve("two.zip"), "a.fearless", "b.fearless");
    for (var n : List.of("a", "b", "c")){ send("Register "+b16(root.resolve(n))).is("#Refused\n#No fearless project is at the path [###]."); }
  }
  @Test void aBrokenZipIsRefusedWithTheReason() throws IOException{
    var good= Files.readAllBytes(zip(root.resolve("good.zip"), "hello.fearless", "_hello/a.fear"));
    var folder= Files.createDirectories(root.resolve("any"));
    var zip= folder.resolve("x.zip");
    var register= "Register "+b16(folder);
    Files.writeString(zip, "not a zip\n");
    var broken= "#Refused\n#The zip file at the path [###]x.zip[###] can not be read: [###]\nThis usually comes from a file that is not a zip, or from a zip that was cut short while it was copied or downloaded.";
    send(register).is(broken);
    Files.write(zip, Arrays.copyOf(good, good.length-30));
    send(register).is(broken);
    Files.write(zip, good);
    applied(register);
    Files.write(zip, Arrays.copyOf(good, good.length-30));
    send("Kind Name(hello) code").is(broken);
    send("Names").is("#Applied\n#{\"available\":null,\"busy\":null}");
    Files.write(zip, good);
    applied("RefreshCache");
    applied("Kind Name(hello) code");
    var restore= denying(zip, Set.of(), AclEntryPermission.READ_DATA);
    try{
      applied("RefreshCache");
      send("Names").is("#Applied\n#{\"available\":null,\"busy\":null}");
      send("Kind Full(hello "+b16(folder)+") idle").is("#Refused\n#[###]AccessDenied[###]x.zip[###]");
    }
    finally{ restore.run(); }
    applied("RefreshCache");
    applied("Kind Name(hello) idle");
  }
  @Test void editsOfOneProject() throws IOException{
    registered("hello", "code");
    registered("notes", "data");
    applied("Mount Name(hello) hello.Diary Name(notes)");
    applied("Attenuate Name(hello) hello.Main base.NoManager hello.NoGui");
    send("Metadata").is("#Applied\n#[{\"attenuators\":{\"hello.Main\":[\"base.NoManager\",\"hello.NoGui\"]},\"kind\":\"code\",\"mounts\":{\"hello.Diary\":\"notes\"},[###]},{[###]\"kind\":\"data\"[###]}]");
    applied("Unmount Name(hello) hello.Diary");
    applied("Attenuate Name(hello) hello.Main ");
    send("Metadata").is("#Applied\n#[{\"attenuators\":null,\"kind\":\"code\",\"mounts\":null,[###]},{[###]}]");
  }
  @Test void forgetStartsAReconcile() throws IOException{
    registered("hello", "code");
    world.calls.clear();
    applied("Forget Name(hello)");
    assertEquals(List.of("reconcile [fearless=base.IconsFearless.png] asks []"), world.calls);
    send("Metadata").is("#Applied\n#null");
    send("Forget Name(hello)").is("#Refused\n#The name \"hello\" is not the name of any registered project.");
  }
  @Test void aNameThatIsNotCurrentIsRefusedAndTheNamesAreReadAgain() throws IOException{
    var p= registered("hello", "code");
    Files.move(p.resolve("hello.fearless"), p.resolve("hi.fearless"));
    send("Compile Name(hello)").is("#Refused\n#The name \"hello\" is not the name of the project at the path [###]");
    send("Names").is("#Applied\n#{\"available\":{\"hi\":[###]},\"busy\":null}");
  }
  @Test void compileThatEndsWithNoOutput() throws IOException{
    var p= registered("hello", "code");
    var follower= send("Follow Name(hello)");
    world.calls.clear();
    var sender= send("Compile Name(hello)");
    sender.is("#Applied\n#");
    assertTrue(sender.closed);
    send("Compile Name(hello)").is("#Refused\n#The project \"hello\" is busy[###]");
    send("Names").is("#Applied\n#{\"available\":null,\"busy\":{\"hello\":[###]}}");
    world.started.getFirst().ended.run();
    follower.is("#Applied\n##Compile Full(hello "+b16(p)+")\n##Terminated\n#");
    assertFalse(follower.closed);
    assertEquals(List.of("chooseExtensions hello", txtAssociation, "createShortcuts hello"), world.calls);
    sender.is("#Applied\n#");
  }
  Path compiled(String name, RuntimeException... fails) throws IOException{
    var p= registered(name, "code");
    applied("Compile Name("+name+")");
    world.calls.clear();
    world.fails.addAll(List.of(fails));
    world.started.getLast().ended.run();
    return p;
  }
  static String result(Path project) throws IOException{ return Files.readString(project.resolve(".fearless_out").resolve("last_compile_result.txt")); }
  static String notCompiled(String name, String why){ return "The project at the path\n[###]"+name+"\"\nis not compiled"+why; }
  static final String noAssociation= "reconcile [fearless=base.IconsFearless.png] asks []";
  static final String txtAssociation= "reconcile [fearless=base.IconsFearless.png, txt=icon.png] asks [txt]";
  static final WrongExtension wrong= new WrongExtension("txt", "broken icon");
  @Test void aProjectWithAWrongExtensionIsNotCompiled() throws IOException{
    var p= compiled("hello", wrong);
    var text= notCompiled("hello", ", because of the claim of hello on txt.\nbroken icon");
    Err.strCmp("AssociationError\n"+text, result(p));
    Err.strCmp(text, String.join("|", world.shown));
    assertEquals(List.of("chooseExtensions hello", txtAssociation, noAssociation), world.calls);
  }
  @Test void aWrongExtensionOfAnotherProjectDoesNotStopTheCompiledOne() throws IOException{
    var broken= registered("broken", "code");
    world.claiming = List.of("broken");
    var good= compiled("good", wrong);
    Err.strCmp("AssociationError\n"+notCompiled("broken", "[###]"), result(broken));
    assertFalse(Files.exists(good.resolve(".fearless_out")));
    assertEquals(List.of("chooseExtensions good", "reconcile [fearless=base.IconsFearless.png, txt=icon.png] asks []", noAssociation, "createShortcuts good"), world.calls);
  }
  @Test void twoProjectsWithTheSameWrongExtensionGiveOneError() throws IOException{
    var a= registered("one", "code");
    var b= compiled("two", wrong);
    var text= notCompiled("one", ", because of the claim of one on txt.\n")+notCompiled("two", ", because of the claim of two on txt.\nbroken icon");
    Err.strCmp(text, String.join("|", world.shown));
    Err.strCmp("AssociationError\n"+text, result(a));
    Err.strCmp("AssociationError\n"+text, result(b));
  }
  @Test void aReconcileThatWaitedLeavesOutTheProjectThatFailedMeanwhile() throws IOException{
    world.reconcilesWait = true;
    registered("hello", "code");
    applied("Compile Name(hello)");
    world.started.getLast().ended.run();
    assertEquals(3, world.waiting.size());
    world.calls.clear();
    world.fails.add(wrong);
    world.reconciles();
    assertEquals(1, world.shown.size());
    assertEquals(List.of("reconcile [fearless=base.IconsFearless.png, txt=icon.png] asks []", noAssociation, noAssociation, noAssociation), world.calls);
  }
  @Test void anyOtherErrorOfAReconcileIsOfTheCompiledProject() throws IOException{
    var other= registered("other", "code");
    var p= compiled("hello", new Refused("the desktop does not let"), new IllegalStateException("still not"));
    Err.strCmp("AssociationError\n"+notCompiled("hello", ".\nthe desktop does not let"), result(p));
    assertFalse(Files.exists(other.resolve(".fearless_out")));
    assertEquals(List.of("chooseExtensions hello", txtAssociation, "reconcile [fearless=base.IconsFearless.png, txt=icon.png] asks []"), world.calls);
    assertEquals(2, world.shown.size());
    Err.strCmp("[###]still not[###]", world.shown.getLast());
  }
  @Test void aGoodCompileMakesTheProjectCompiledAgain() throws IOException{
    var p= compiled("hello", wrong);
    applied("Compile Name(hello)");
    world.calls.clear();
    Files.writeString(p.resolve(".fearless_out").resolve("last_compile_result.txt"), "Accepted code");
    world.started.getLast().ended.run();
    assertEquals("Accepted code", result(p));
    assertEquals(List.of("chooseExtensions hello", txtAssociation, "createShortcuts hello"), world.calls);
  }
  @Test void onlyTheReconcileOfACompileMakesShortcutFiles() throws IOException{
    registered("hello", "code");
    applied("Kind Name(hello) idle");
    assertEquals(List.of(), world.calls.stream().filter(c -> c.startsWith("createShortcuts")).toList());
  }
  @Test void compileThatFails() throws IOException{
    var p= registered("hello", "code");
    var follower= send("Follow Name(hello)");
    world.calls.clear();
    var sender= send("Compile Name(hello)");
    world.started.getFirst().prints("bad ");
    world.started.getFirst().prints("code\0\n");
    world.started.getFirst().ended.run();
    follower.is("#Applied\n##Compile Full(hello "+b16(p)+")\n##CompileError\n#bad code<0>\n#Terminated\n#");
    assertEquals("CompileError\nbad code\0\n", Files.readString(p.resolve(".fearless_out").resolve("last_compile_result.txt")));
    assertEquals(List.of(), world.calls);
    sender.is("#Applied\n#");
  }
  @Test void runGoesToTheFollowersOnly() throws IOException{
    var p= registered("hello", "code");
    var late= send("Follow Name(hello)");
    var sender= send("Run Name(hello) hello.Main NoFile");
    sender.is("#Applied\n#");
    var main= world.started.getFirst();
    main.prints("early");
    var later= send("Follow Name(hello)");
    main.prints(" late");
    applied("Run Name(hello) hello.Main NoFile");
    applied("Run Name(hello) hello.Main "+b16(root.resolve("file.txt")));
    assertEquals(1, world.started.size());
    assertEquals(List.of(root.resolve("file.txt")), main.inputs);
    main.ended.run();
    late.is("#Applied\n##Run Full(hello "+b16(p)+") hello.Main NoFile\n#early late#Terminated\n#");
    later.is("#Applied\n# late#Terminated\n#");
    sender.is("#Applied\n#");
    send("Names").is("#Applied\n#{\"available\":{\"hello\":[###]},\"busy\":null}");
  }
  @Test void forgetOfAPathThatIsNotRegisteredIsRefused() throws IOException{
    send("Forget "+b16(project("nobody"))).is("#Refused\n#No registered project is at the path [###].");
    registered("hello", "code");
    send("Forget "+b16(project("nobody"))).is("#Refused\n#No registered project is at the path [###].");
  }
  @Test void aProjectInsideTheManagerFolderIsRefused() throws IOException{
    var inside= Files.createDirectories(root.resolve("manager").resolve("inner"));
    Files.writeString(inside.resolve("inner.fearless"), "\n");
    send("Register "+b16(inside)).is("#Refused\n#No fearless project is at the path [###].");
  }
  @Test void terminateEndsTheMainAndAFollowerThatGoesAwayDoesNot() throws IOException{
    registered("hello", "code");
    var follower= send("Follow Name(hello)");
    applied("Run Name(hello) hello.Main NoFile");
    m.closed(follower);
    var main= world.started.getFirst();
    assertFalse(main.terminated);
    var terminate= send("Terminate Name(hello)");
    assertTrue(main.terminated);
    main.ended.run();
    terminate.is("#Applied\n#");
    send("Terminate Name(hello)").is("#Refused\n#The project at the path [###] is not busy.");
  }
  @Test void theErrorOfABusyProjectNamesTheRunningMain() throws IOException{
    registered("hello", "code");
    applied("Run Name(hello) hello.Main NoFile");
    send("Forget Name(hello)").is("#Refused\n#The project \"hello\" is busy: the main \"hello.Main\" is running.");
    send("DeleteCache Name(hello)").is("#Refused\n#The project \"hello\" is busy: the main \"hello.Main\" is running.");
  }
  @Test void theErrorOfTwoProjectsWithOneNameNamesThatName() throws IOException{
    applied("Register "+b16(project("hello")));
    var other= Files.createDirectories(root.resolve("other"));
    Files.writeString(other.resolve("hello.fearless"), "\n");
    send("Register "+b16(other)).is("#Refused\n#The new record of the registered projects is not valid: two projects have the name \"hello\".");
  }
  @Test void afterTheAnswerOfTerminateTheProjectIsNotBusy() throws IOException{
    registered("hello", "code");
    applied("Run Name(hello) hello.Main NoFile");
    var terminate= send("Terminate Name(hello)");
    var compile= send("Compile Name(hello)");
    world.started.getFirst().ended.run();
    terminate.is("#Applied\n#");
    compile.is("#Applied\n#");
  }
  @Test void theTerminateOfACompileWithErrorsOfAMountedProjectEndsTheMain() throws IOException{
    registered("hello", "code");
    registered("notes", "data");
    applied("Mount Name(hello) hello.Diary Name(notes)");
    applied("Run Name(hello) hello.Main NoFile");
    applied("Compile Name(notes)");
    var main= world.started.get(0);
    var compile= world.started.get(1);
    compile.prints("bad code\n");
    var terminate= send("Terminate Name(notes)");
    assertTrue(compile.terminated);
    compile.ended.run();
    assertTrue(main.terminated);
    main.ended.run();
    terminate.is("#Applied\n#");
  }
  private void wrongMetadata(String project, String expected) throws IOException{
    var path= root.resolve("hello");
    var text= project.replace("PATH", Info.msg(Desk.tagged(path)).str());
    assertEquals(text, Info.parse(text).orElseThrow().str());
    send("EditMetadata "+text).is("#Refused\n#"+expected.replace("PATH", "at the path "+Desk.tagged(path)));
    send("Metadata").is("#Applied\n#null");
  }
  @Test void theErrorOfWrongMetadataNamesWhatIsWrong() throws IOException{
    var all= "a project has the keys attenuators, kind, mounts and path.";
    var type= "the name of a type with its package, such as my_game.Player.";
    var name= "the name of a project: a name has only a to z, 0 to 9 and _, starts with no digit, and is not a reserved name such as con.";
    var path= "a path is written as Str:\"..\", it is absolute, and no name in the path is empty, \".\" or \"..\".";
    wrongMetadata("{\"a\":\"b\"}", "The new record of the registered projects is not valid: it is not a list [..] of projects.");
    wrongMetadata("[\"hello\"]", "A project has no path: "+all);
    wrongMetadata("[{\"attenuators\":null,\"kind\":\"idle\",\"mounts\":null}]", "A project has no path: "+all);
    wrongMetadata("[{\"attenuators\":null,\"kind\":\"idle\",\"mounts\":null,\"path\":null}]", "A project has no path: "+all);
    wrongMetadata("[{\"attenuators\":null,\"kind\":\"idle\",\"path\":PATH}]", "In the project PATH there is no mounts: "+all);
    wrongMetadata("[{\"attenuators\":null,\"kind\":\"idle\",\"mount\":null,\"path\":PATH}]", "\"mount\" is not a key of a project: "+all);
    wrongMetadata("[{\"attenuators\":null,\"kind\":\"idle\",\"mounts\":null,\"path\":\"hello\"}]", "In the project at the path hello that path is wrong: "+path);
    wrongMetadata("[{\"attenuators\":null,\"kind\":\"idle\",\"mounts\":null,\"path\":\"Str:\\\"hello\\\"\"}]", "In the project at the path Str:\"hello\" that path is wrong: "+path);
    wrongMetadata("[{\"attenuators\":null,\"kind\":\"datta\",\"mounts\":null,\"path\":PATH}]", "\"datta\" is not a kind: a kind is idle, code or data.");
    wrongMetadata("[{\"attenuators\":null,\"kind\":null,\"mounts\":null,\"path\":PATH}]", "The kind of the project PATH is null, which is not a kind: a kind is idle, code or data.");
    wrongMetadata("[{\"attenuators\":null,\"kind\":\"code\",\"mounts\":\"notes\",\"path\":PATH}]", "In the project PATH the mounts are neither null nor a map {..}.");
    wrongMetadata("[{\"attenuators\":null,\"kind\":\"code\",\"mounts\":{\"Notes\":\"notes\"},\"path\":PATH}]", "\"Notes\" is not "+type);
    wrongMetadata("[{\"attenuators\":null,\"kind\":\"code\",\"mounts\":{\"\":\"notes\"},\"path\":PATH}]", "\"\" is not "+type);
    wrongMetadata("[{\"attenuators\":null,\"kind\":\"code\",\"mounts\":{\"hello.Notes\":\"con\"},\"path\":PATH}]", "\"con\" is not "+name);
    wrongMetadata("[{\"attenuators\":null,\"kind\":\"code\",\"mounts\":{\"hello.Notes\":\"My notes\"},\"path\":PATH}]", "\"My notes\" is not "+name);
    wrongMetadata("[{\"attenuators\":null,\"kind\":\"code\",\"mounts\":{\"hello.Notes\":[\"notes\"]},\"path\":PATH}]", "The mount of \"hello.Notes\" is [\"notes\"], which is not "+name);
    wrongMetadata("[{\"attenuators\":{\"hello.Main\":\"base.NoManager\"},\"kind\":\"code\",\"mounts\":null,\"path\":PATH}]", "The attenuators of \"hello.Main\" are neither null nor a list [..].");
    wrongMetadata("[{\"attenuators\":{\"hello.Main\":[\"NoManager\"]},\"kind\":\"code\",\"mounts\":null,\"path\":PATH}]", "\"NoManager\" is not "+type);
    wrongMetadata("[{\"attenuators\":{\"hello.Main\":[null]},\"kind\":\"code\",\"mounts\":null,\"path\":PATH}]", "An attenuator of \"hello.Main\" is null, which is not "+type);
  }
  @Test void aFileWithNothingAfterItsLastDotHasNoOpener() throws IOException{
    registered("hello", "code");
    send("Open "+b16(root.resolve("a."))).is("#Refused\n#No main of a registered fearless project opens the file "+Desk.tagged(root.resolve("a."))+".");
  }
  @Test void aFileWhoseNameIsNotTextIsNoProjectFile() throws IOException{
    var p= project("hello");
    Files.writeString(p.resolve("a\u007F.fearless"), "\n");
    applied("Register "+b16(p));
    send("Names").is("#Applied\n#{\"available\":{\"hello\":[###]},\"busy\":null}");
  }
  @Test void aFolderNamedWithAFinalDotIsNotTheFolderWithoutThatDot() throws IOException{
    var hello= project("hello");
    var dot= root.resolve("hello.");
    Files.writeString(root.resolve("info"), "null");
    send("EditMetadata "+b16(root.resolve("info."))).is("#Refused\n#[###]");
    if (tools.Fs.isWindows()){
      Stream.of("Register "+b16(dot), "Register "+b16(root.resolve("hello..")), "Open "+b16(dot.resolve("hello.fearless"))).forEach(m -> send(m).is("#Refused\n#No fearless project is at the path [###]."));
      applied("Register "+b16(hello));
      return;
    }
    Files.createDirectories(dot);
    Files.move(hello.resolve("hello.fearless"), dot.resolve("hello.fearless"));
    send("Register "+b16(hello)).is("#Refused\n#No fearless project is at the path [###].");
    applied("Register "+b16(dot));
  }
  @Test void aLinkNamedAsAProjectFileIsNoProjectFile() throws IOException{
    var marker= Files.writeString(root.resolve("elsewhere.txt"), "\n");
    var folder= Files.createDirectories(root.resolve("hello"));
    link(folder.resolve("hello.fearless"), marker);
    send("Register "+b16(folder)).is("#Refused\n#No fearless project is at the path [###].");
  }
  @Test void aLinkToAProjectFolderIsNoProjectFolder() throws IOException, InterruptedException{
    var hello= project("hello");
    var shown= link(root.resolve("shown"), hello);
    send("Register "+b16(shown)).is("#Refused\n#No fearless project is at the path [###].");
    if (tools.Fs.isWindows()){
      var joined= root.resolve("joined");
      assertEquals(0, new ProcessBuilder("cmd", "/c", "mklink", "/J", joined.toString(), hello.toString()).start().waitFor());
      send("Register "+b16(joined)).is("#Refused\n#No fearless project is at the path [###].");
    }
    send("Metadata").is("#Applied\n#null");
  }
  @Test void aRegisteredPathWithAFileThereDoesNotHoldANewProject() throws IOException{
    var outer= Files.createDirectories(root.toRealPath().resolve("outer"));
    Files.writeString(outer.resolve("outer.fearless"), "\n");
    var inner= Files.createDirectories(outer.resolve("inner"));
    Files.writeString(inner.resolve("inner.fearless"), "\n");
    applied("Register "+b16(inner));
    tools.Fs.rmTree(inner);
    Files.writeString(inner, "\n");
    applied("Register "+b16(outer));
  }
  static Runnable denying(Path folder, Set<PosixFilePermission> left, AclEntryPermission denied) throws IOException{
    if (Files.getFileStore(folder).supportsFileAttributeView(PosixFileAttributeView.class)){
      var old= Files.getPosixFilePermissions(folder);
      Files.setPosixFilePermissions(folder, left);
      return () -> tools.Fs.ofV(() -> Files.setPosixFilePermissions(folder, old));
    }
    var view= Files.getFileAttributeView(folder, AclFileAttributeView.class);
    var old= view.getAcl();
    var deny= AclEntry.newBuilder().setType(AclEntryType.DENY).setPrincipal(view.getOwner()).setPermissions(denied).build();
    view.setAcl(Stream.concat(Stream.of(deny), old.stream()).toList());
    return () -> tools.Fs.ofV(() -> view.setAcl(old));
  }
  @Test void aFolderThatCanNotBeListedHoldsNoProject() throws IOException{
    var restore= denying(Files.createDirectories(root.resolve("hidden")), Set.of(), AclEntryPermission.LIST_DIRECTORY);
    try{ send("Register "+b16(root.resolve("hidden"))).is("#Refused\n#No fearless project is at the path [###]."); }
    finally{ restore.run(); }
    send("Metadata").is("#Applied\n#null");
  }
  @Test void aProjectFolderThatCanNotBeWrittenIsRefused() throws IOException{
    var p= project("hello");
    var restore= denying(p, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_EXECUTE), AclEntryPermission.ADD_SUBDIRECTORY);
    try{ send("Register "+b16(p)).is("#Refused\n#[###]AccessDenied[###]hello[###]"); }
    finally{ restore.run(); }
    send("Metadata").is("#Applied\n#null");
  }
  @Test void aProjectWhoseIconsCanNotBeReadGetsNoShortcutFiles() throws IOException{
    var p= registered("hello", "code");
    applied("Compile Name(hello)");
    world.calls.clear();
    world.iconsFail = Optional.of(new Refused("no icon"));
    world.started.getFirst().ended.run();
    assertEquals(List.of("chooseExtensions hello", noAssociation), world.calls);
    Err.strCmp(notCompiled("hello", ".\nno icon"), String.join("|", world.shown));
    Err.strCmp("AssociationError\n"+notCompiled("hello", ".\nno icon"), result(p));
  }
  @Test void aRegisterWhileACompileRunsIsApplied() throws IOException{
    registered("hello", "code");
    applied("Compile Name(hello)");
    applied("Register "+b16(project("other")));
    send("Kind Name(hello) data").is("#Refused\n#The project \"hello\" is busy: a compile is running.");
  }
  @Test void aProbeFileLeftInTheCacheDoesNotStopTheRegister() throws IOException{
    var p= project("hello");
    Files.createDirectories(p.resolve(".fearless_out"));
    Files.writeString(p.resolve(".fearless_out").resolve("time_probe_b.txt"), "");
    applied("Register "+b16(p));
  }
  @Test void aRegisteredPathWithNoFolderThereDoesNotHoldANewProject() throws IOException{
    var outer= Files.createDirectories(root.toRealPath().resolve("outer"));
    Files.writeString(outer.resolve("outer.fearless"), "\n");
    var inner= Files.createDirectories(outer.resolve("inner"));
    Files.writeString(inner.resolve("inner.fearless"), "\n");
    applied("Register "+b16(inner));
    tools.Fs.rmTree(inner);
    applied("Register "+b16(outer));
  }
  static Path link(Path link, Path target) throws IOException{
    try{ return Files.createSymbolicLink(link, target); }
    catch (java.nio.file.FileSystemException e){
      if (!tools.Fs.isWindows()){ throw e; }
      return org.junit.jupiter.api.Assertions.fail("Agent on Windows: this process cannot create symbolic links, so this test cannot check them. Turn on Developer Mode (Settings, System, For developers), or run the tests with the privilege to create symbolic links.");
    }
  }
  @Test void aMountedProjectIsBusyAndItsTerminateEndsTheMain() throws IOException{
    registered("hello", "code");
    registered("notes", "data");
    applied("Mount Name(hello) hello.Diary Name(notes)");
    applied("Run Name(hello) hello.Main NoFile");
    assertEquals(List.of("lock [notes]", "compile notes", "run hello.Main", "unlock"), world.calls.stream().filter(c -> !c.startsWith("reconcile")).toList());
    send("Names").is("#Applied\n#{\"available\":null,\"busy\":{\"hello\":[###],\"notes\":[###]}}");
    send("Kind Name(notes) idle").is("#Refused\n#The change touches a project used by the running main \"hello.Main\" of the project \"hello\".");
    send("DeleteCache Name(notes)").is("#Refused\n#The project \"notes\" is busy: a running main mounts it.");
    applied("Terminate Name(notes)");
    assertTrue(world.started.getFirst().terminated);
  }
  @Test void changesTellsTheEditsAndNotTheBusy() throws IOException{
    var changes= send("Changes");
    registered("hello", "code");
    changes.is("#Applied\n##Changed\n##Changed\n#");
    applied("Kind Name(hello) code");
    applied("Run Name(hello) hello.Main NoFile");
    world.started.getFirst().ended.run();
    changes.is("#Applied\n##Changed\n##Changed\n#");
  }
  @Test void refreshCacheEndsOnlyTheMainWhoseNameChanges() throws IOException{
    var a= registered("first", "code");
    registered("second", "code");
    applied("Run Name(first) first.Main NoFile");
    applied("Run Name(second) second.Main NoFile");
    Files.move(a.resolve("first.fearless"), a.resolve("other.fearless"));
    var refresh= send("RefreshCache");
    assertTrue(world.started.get(0).terminated);
    assertFalse(world.started.get(1).terminated);
    world.started.get(0).ended.run();
    refresh.is("#Applied\n#");
    send("Names").is("#Applied\n#{\"available\":{\"other\":[###]},\"busy\":{\"second\":[###]}}");
  }
  @Test void quitEndsTheMainsAndAnswersLast() throws IOException{
    registered("hello", "code");
    var follower= send("Follow Name(hello)");
    applied("Run Name(hello) hello.Main NoFile");
    var sender= send("Quit");
    var main= world.started.getFirst();
    assertTrue(main.terminated);
    main.ended.run();
    follower.is("#Applied\n##Run [###]\n##Terminated\n#");
    sender.is("#Applied\n#");
    assertTrue(quit);
  }
  @Test void theTrayMenuRunsTheGuiAndQuits() throws IOException{
    m.tray();
    world.open.run();
    assertEquals(1, world.shown.size());
    Err.strCmp("[###]\"manager_gui\"[###]", world.shown.getFirst());
    registered("manager_gui", "code");
    world.open.run();
    assertEquals(List.of("run manager_gui.ManagerGui [] Optional.empty"), world.started.stream().map(s -> s.what).toList());
    world.open.run();
    assertEquals(1, world.started.size());
    assertEquals(1, world.shown.size());
    world.quit.run();
    assertTrue(world.started.getFirst().terminated);
    world.started.getFirst().ended.run();
    assertTrue(quit);
  }
  @Test void packagesInfo() throws IOException{
    registered("hello", "code");
    send("Packages Name(hello)").is("#Applied\n#{\"state\":\"notCompiled\"}");
    send("PackageInfo Name(hello) base").is("#Applied\n#{\"base\":null}");
    send("PackageInfo Name(hello) app").is("#Applied\n#{\"mains\":null}");
    send("PackageInfo Name(hello) other").is("#Refused\n#The package \"other\" of the project \"hello\" has no info file.");
  }
  @Test void openRunsTheOneMainThatOpensTheFile() throws IOException{
    registered("hello", "code");
    send("Open "+b16(root.resolve("a.TxT"))).is("#Applied\n#");
    assertEquals(List.of("run hello.Open [] Optional[a.TxT]"), world.started.stream().map(s -> s.what).toList());
    assertEquals(List.of(), world.offered);
    assertEquals(List.of(), world.shown);
  }
  @Test void openRunsTheMainThatThePersonPicks() throws IOException{
    registered("hello", "code");
    world.mains = List.of("hello.A", "hello.B");
    var c= send("Open "+b16(root.resolve("a.txt")));
    assertEquals(List.of("hello.A of the project hello", "hello.B of the project hello"), world.offered.stream().map(Dialogs::row).toList());
    assertFalse(c.closed);
    send("Names").is("#Applied\n#{\"available\":{\"hello\":[###]},\"busy\":null}");
    world.picked.accept(Optional.of(world.offered.getLast()));
    c.is("#Applied\n#");
    assertTrue(c.closed);
    assertEquals(List.of("run hello.B [] Optional[a.txt]"), world.started.stream().map(s -> s.what).toList());
  }
  @Test void openRunsNothingWhenThePersonPicksNoMain() throws IOException{
    registered("hello", "code");
    world.mains = List.of("hello.A", "hello.B");
    var c= send("Open "+b16(root.resolve("a.txt")));
    world.picked.accept(Optional.empty());
    c.is("");
    assertTrue(c.closed);
    assertEquals(List.of(), world.started);
  }
  @Test void openOfAFileThatNoMainOpensShowsTheError() throws IOException{
    registered("hello", "code");
    var error= "No main of a registered fearless project opens the file "+Desk.tagged(root.resolve("a.foo"))+".";
    send("Open "+b16(root.resolve("a.foo"))).is("#Refused\n#"+error);
    assertEquals(List.of(error), world.shown);
  }
  @Test void openOfAProjectFileRegistersTheProject() throws IOException{
    var p= project("hello");
    applied("Open "+b16(p.resolve("hello.fearless")));
    send("Names").is("#Applied\n#{\"available\":{\"hello\":[###]},\"busy\":null}");
  }
  @Test void theErrorOfTheMessageThatOpenBecomesIsShown() throws IOException{
    send("Open "+b16(root.resolve("gone").resolve("gone.fearless"))).is("#Refused\n#No fearless project is at the path [###].");
    assertEquals(1, world.shown.size());
  }
  @Test void theErrorOfAnotherMessageIsNotShown(){
    send("Forget Name(hello)").is("#Refused\n#[###]");
    assertEquals(List.of(), world.shown);
  }
  @Test void eachChangeOfTheProjectsReconcilesAndAsksOnlyForTheChangedOnes() throws IOException{
    registered("hello", "code");
    assertEquals("reconcile [fearless=base.IconsFearless.png, txt=icon.png] asks [txt]", world.calls.getLast());
    project("other");
    applied("Register "+b16(root.resolve("other")));
    assertEquals("reconcile [fearless=base.IconsFearless.png, txt=icon.png] asks []", world.calls.getLast());
    applied("Kind Name(hello) idle");
    assertEquals("reconcile [fearless=base.IconsFearless.png] asks []", world.calls.getLast());
  }
  @Test void anExtensionWithTwoIconsShowsTheConflictIcon() throws IOException{
    world.icons = List.of(root.resolve("icon.png"), root.resolve("other.png"));
    registered("hello", "code");
    assertEquals("reconcile [fearless=base.IconsFearless.png, txt=base.IconsConflict.png] asks [txt]", world.calls.getLast());
  }
  @Test void aReconcileThatStartsAgainReadsTheProjectsAgain() throws IOException{
    registered("hello", "code");
    var again= world.again;
    applied("Forget Name(hello)");
    world.calls.clear();
    again.run();
    assertEquals(List.of("reconcile [fearless=base.IconsFearless.png] asks []"), world.calls);
  }
  @Test void aReconcileDoesNotStartAgainAfterTheQuit() throws IOException{
    registered("hello", "code");
    applied("Quit");
    world.calls.clear();
    world.again.run();
    assertEquals(List.of(), world.calls);
  }
  @Test void whatThePersonPicksAfterTheQuitIsRefused() throws IOException{
    registered("hello", "code");
    world.mains = List.of("hello.A", "hello.B");
    var c= send("Open "+b16(root.resolve("a.txt")));
    applied("Quit");
    world.picked.accept(Optional.of(world.offered.getFirst()));
    c.is("#Refused\n#The Fearless manager is quitting.");
    assertTrue(c.closed);
  }
  @Test void openWithTwoMainsAndNoScreenIsRefused() throws IOException{
    registered("hello", "code");
    world.mains = List.of("hello.A", "hello.B");
    world.noScreen = true;
    var c= send("Open "+b16(root.resolve("a.txt")));
    c.is("#Refused\n#no screen");
    assertTrue(c.closed);
  }
  @Test void aProjectWhoseOldCacheCanNotBeDeletedIsNotRegistered() throws IOException{
    var p= project("hello");
    var info= Info.list(List.of(Info.map(Map.of("path", Info.msg(Desk.tagged(p)), "kind", Info.msg("idle"), "mounts", Info.empty, "attenuators", Info.empty))));
    org.junit.jupiter.api.Assertions.assertThrows(Refused.class, () -> m.editMetadata(info, _ -> { throw new Refused("old cache"); }));
    send("Metadata").is("#Applied\n#null");
  }
  @Test void aCacheThatIsALinkIsRefusedWithTheFolderOfItsProject() throws IOException{
    var p= project("hello");
    link(p.resolve(".fearless_out"), Files.createDirectories(root.resolve("elsewhere")));
    send("Register "+b16(p)).is("#Refused\n#[###]hello[###]");
  }
  @Test void aFileErrorOfAReconcileIsShown() throws IOException{
    var p= registered("hello", "code");
    world.iconsFail = Optional.of(new java.io.UncheckedIOException(new IOException("disk full")));
    applied("Kind Name(hello) idle");
    applied("Kind Name(hello) code");
    Err.strCmp(notCompiled("hello", ".\nA file operation failed.\n[###]disk full[###]"), world.shown.getFirst());
    Err.strCmp("AssociationError\n"+notCompiled("hello", ".\nA file operation failed.\n[###]disk full[###]"), result(p));
  }
  @Test void aMessageAfterTheQuitIsRefused(){
    applied("Quit");
    var c= send("Names");
    c.is("#Refused\n#The Fearless manager is quitting.");
    assertTrue(c.closed);
  }
  @Test void aCompileErrorThatCanNotBeWrittenIsShown() throws IOException{
    var p= registered("hello", "code");
    applied("Compile Name(hello)");
    world.started.getFirst().prints("bad");
    var restore= denying(Files.createDirectories(p.resolve(".fearless_out")), Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_EXECUTE), AclEntryPermission.ADD_FILE);
    try{ world.started.getFirst().ended.run(); }
    finally{ restore.run(); }
    Err.strCmp("A file operation failed.\n[###]last_compile_result.txt", String.join("", world.shown));
    send("Names").is("#Applied\n#{\"available\":{\"hello\"[###]},\"busy\":null}");
  }
  @Test void aProjectFolderDeletedDuringItsCompileStaysDeleted() throws IOException{
    var p= registered("hello", "code");
    applied("Compile Name(hello)");
    world.started.getFirst().prints("bad");
    tools.Fs.rmTree(p);
    world.started.getFirst().ended.run();
    assertFalse(Files.exists(p));
    assertEquals(List.of(), world.shown);
  }
  @Test void quitWaitsForTheReconciles(){
    applied("Quit");
    assertEquals(List.of("endReconciles"), world.calls);
    assertTrue(quit);
  }
}
