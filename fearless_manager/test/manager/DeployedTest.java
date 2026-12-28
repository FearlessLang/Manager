package manager;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import coordinator.MainsInfo;
import tools.ChildJvm;
import tools.Fs;
import tools.JavacTool;
import utils.Err;

class DeployedTest{
  static{ Err.setUp(org.opentest4j.AssertionFailedError.class, org.junit.jupiter.api.Assertions::assertEquals, org.junit.jupiter.api.Assertions::assertTrue); }
  @TempDir Path root;
  static void info(Path file, MainsInfo m) throws IOException{
    Files.createDirectories(file.getParent());
    var manifest= m.print().replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
    Files.writeString(file, "{\"inputsSnapshot\":\"\",\n\"manifest\":\""+manifest+"\",\n\"types\":[]}\n");
  }
  static void restore(String key, String value){
    if (value == null){ System.clearProperty(key); return; }
    System.setProperty(key, value);
  }
  void createShortcuts(Path home) throws IOException{
    var app= root.resolve("app");
    info(app.resolve("stdLib").resolve("baseCache").resolve("_base.info"), new MainsInfo(Map.of()));
    var project= Files.createDirectories(root.resolve("hello"));
    Files.writeString(project.resolve("hello.fearless"), "\n");
    var claim= new MainsInfo.Claim("base.IconsFearless", "icons/fearless.png", "", "", "", "fapp001");
    info(project.resolve(".fearless_out").resolve("_hello.info"), new MainsInfo(Map.of("hello.Main", new MainsInfo.Main(List.of(claim), List.of(), List.of(claim)))));
    var keys= List.of("user.home", JavacTool.appDirKey, JavacTool.launcherKey);
    var saved= keys.stream().map(System::getProperty).toList();
    System.setProperty("user.home", home.toString());
    System.setProperty(JavacTool.appDirKey, app.toString());
    System.setProperty(JavacTool.launcherKey, JavacTool.consoleKey);
    Deployed.env = Map.<String,String>of()::get;
    try{ new Deployed(null, root.resolve("manager")).shortcuts(new World.Proj(Info.map(Map.of("path", Info.msg(Desk.tagged(project)))))).run(); }
    finally{ Deployed.env = System::getenv; for (var i= 0; i < keys.size(); i += 1){ restore(keys.get(i), saved.get(i)); } }
  }
  @Test void theErrorOfAProjectThatIsNotCodeNamesTheProjectAndNotItsFolder() throws IOException{
    var folder= Files.createDirectories(root.resolve("hello_folder"));
    var p= new World.Proj(Info.map(Map.of("path", Info.msg(Desk.tagged(folder)), "kind", Info.msg("idle"))));
    var e= assertThrows(Refused.class, () -> new Deployed(null, root.resolve("manager")).checkCanRun("hello", p, "hello.Main"));
    assertEquals("The project \"hello\" is not of kind code: only a project of kind code runs a main.", e.getMessage());
  }
  @Test void anIconThatItsZipFileNoLongerHoldsIsRefused() throws IOException{
    var app= root.resolve("app");
    info(app.resolve("stdLib").resolve("baseCache").resolve("_base.info"), new MainsInfo(Map.of()));
    var project= Files.createDirectories(root.resolve("hello"));
    Files.writeString(project.resolve("hello.fearless"), "\n");
    try (var zip= new ZipOutputStream(Files.newOutputStream(project.resolve("icons.zip")))){
      zip.putNextEntry(new ZipEntry("other.png"));
      zip.write(new byte[]{1});
    }
    var claim= new MainsInfo.Claim("hello.IconsOpen", "icons.zip", "", "open.png", "", "ffile001");
    info(project.resolve(".fearless_out").resolve("_hello.info"), new MainsInfo(Map.of("hello.Open", new MainsInfo.Main(List.of(), List.of(claim), List.of(claim)))));
    var p= new World.Proj(Info.map(Map.of("path", Info.msg(Desk.tagged(project)))));
    var keys= List.of(JavacTool.appDirKey, JavacTool.launcherKey);
    var saved= keys.stream().map(System::getProperty).toList();
    System.setProperty(JavacTool.appDirKey, app.toString());
    System.setProperty(JavacTool.launcherKey, JavacTool.consoleKey);
    try{
      var deployed= new Deployed(null, root.resolve("manager"));
      var e= assertThrows(Refused.class, () -> deployed.claimIconFile(p, "hello.Open", "ffile001"));
      assertEquals("The image of the icon \"hello.IconsOpen\" of the project at the path "+Desk.tagged(project)+" can not be read: compile the project again.", e.getMessage());
      var missing= deployed.iconLines(List.of(p)).get("ffile001");
      assertEquals(1, missing.size());
      assertFalse(Files.exists(missing.getFirst()));
    }
    finally{ for (var i= 0; i < keys.size(); i += 1){ restore(keys.get(i), saved.get(i)); } }
  }
  @Test void anIconFileThatHoldsItsImageIsNotWrittenAgain() throws IOException{
    var app= root.resolve("app");
    info(app.resolve("stdLib").resolve("baseCache").resolve("_base.info"), new MainsInfo(Map.of()));
    var project= Files.createDirectories(root.resolve("hello"));
    Files.writeString(project.resolve("hello.fearless"), "\n");
    Files.write(project.resolve("open.png"), new byte[]{1, 2, 3});
    var claim= new MainsInfo.Claim("hello.IconsOpen", "open.png", "", "", "", "ffile001");
    info(project.resolve(".fearless_out").resolve("_hello.info"), new MainsInfo(Map.of("hello.Open", new MainsInfo.Main(List.of(), List.of(claim), List.of(claim)))));
    Files.createDirectories(root.resolve("manager").resolve("icons"));
    var p= new World.Proj(Info.map(Map.of("path", Info.msg(Desk.tagged(project)))));
    var keys= List.of(JavacTool.appDirKey, JavacTool.launcherKey);
    var saved= keys.stream().map(System::getProperty).toList();
    System.setProperty(JavacTool.appDirKey, app.toString());
    System.setProperty(JavacTool.launcherKey, JavacTool.consoleKey);
    try{
      var deployed= new Deployed(null, root.resolve("manager"));
      var file= deployed.claimIconFile(p, "hello.Open", "ffile001");
      var written= FileTime.from(Instant.parse("2001-01-01T00:00:00Z"));
      Files.setLastModifiedTime(file, written);
      assertEquals(Map.of("ffile001", List.of(file)), deployed.iconLines(List.of(p)));
      assertEquals(written, Files.getLastModifiedTime(file));
      Files.write(file, new byte[]{9});
      assertEquals(file, deployed.claimIconFile(p, "hello.Open", "ffile001"));
      assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(file));
      assertEquals("OpenWith[hello.IconsOpen] of the main \"hello.Open\"", deployed.claimText(p, "ffile001"));
      assertEquals("", deployed.claimText(p, "ffile002"));
    }
    finally{ for (var i= 0; i < keys.size(); i += 1){ restore(keys.get(i), saved.get(i)); } }
  }
  @Test void theFileOfAnSvgIconEndsWithSvg() throws IOException{
    var app= root.resolve("app");
    info(app.resolve("stdLib").resolve("baseCache").resolve("_base.info"), new MainsInfo(Map.of()));
    var icons= Files.createDirectories(app.resolve("stdLib").resolve("base").resolve("icons").resolve("animal"));
    Files.write(icons.resolve("cat.svg"), new byte[]{4});
    Files.write(icons.resolveSibling("conflict.png"), new byte[]{5});
    var project= Files.createDirectories(root.resolve("hello"));
    Files.writeString(project.resolve("hello.fearless"), "\n");
    Files.write(project.resolve("open.svg"), new byte[]{1, 2, 3});
    var claim= new MainsInfo.Claim("hello.IconsOpen", "open.svg", "", "", "", "ffile001");
    info(project.resolve(".fearless_out").resolve("_hello.info"), new MainsInfo(Map.of("hello.Open", new MainsInfo.Main(List.of(), List.of(claim), List.of(claim)))));
    Files.createDirectories(root.resolve("manager").resolve("icons"));
    var keys= List.of(JavacTool.appDirKey, JavacTool.launcherKey);
    var saved= keys.stream().map(System::getProperty).toList();
    System.setProperty(JavacTool.appDirKey, app.toString());
    System.setProperty(JavacTool.launcherKey, JavacTool.consoleKey);
    try{
      var deployed= new Deployed(null, root.resolve("manager"));
      var file= deployed.claimIconFile(new World.Proj(Info.map(Map.of("path", Info.msg(Desk.tagged(project))))), "hello.Open", "ffile001");
      Err.strCmp("[###].svg", file.getFileName().toString());
      assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(file));
      assertEquals(icons.resolve("cat.svg"), deployed.assetFile("base.IconsAnimalCat"));
      assertEquals(icons.resolveSibling("conflict.png"), deployed.assetFile("base.IconsConflict"));
    }
    finally{ for (var i= 0; i < keys.size(); i += 1){ restore(keys.get(i), saved.get(i)); } }
  }
  static List<String> names(Path folder) throws IOException{
    try (var s= Files.list(folder)){ return s.map(f -> f.getFileName().toString()).toList(); }
  }
  @Test void theShortcutFileGoesIntoADesktopThatIsASymbolicLink() throws IOException{
    var shown= Files.createDirectories(root.resolve("shown"));
    var home= Files.createDirectories(root.resolve("home"));
    ManagerTest.link(home.resolve("Desktop"), shown);
    createShortcuts(home);
    assertEquals(List.of("main.fapp001"), names(shown));
    assertEquals("\n", Files.readString(shown.resolve("main.fapp001")));
  }
  @Test void theShortcutFileGoesIntoTheDesktopThatATranslatedDeskNames() throws IOException{
    if (!Fs.isLinux()){ return; }
    var home= root.resolve("home");
    var desktop= Files.createDirectories(home.resolve("Scriv\"ania"));
    Files.createDirectories(home.resolve("Desktop"));
    Files.writeString(Files.createDirectories(home.resolve(".config")).resolve("user-dirs.dirs"), "# written by the desk\nXDG_DESKTOP_DIR=\"$HOME/Desktop\"\nXDG_DESKTOP_DIR=\"$HOME/Scriv\\\"ania\"\nXDG_DOCUMENTS_DIR=\"$HOME/Documenti\"\n");
    createShortcuts(home);
    assertEquals(List.of("main.fapp001"), names(desktop));
    assertEquals(List.of(), names(home.resolve("Desktop")));
  }
  @Test void theShortcutFileGoesNextToTheProjectOnADeskThatNamesNoDesktop() throws IOException{
    if (!Fs.isLinux()){ return; }
    var home= root.resolve("home");
    Files.createDirectories(home.resolve("Desktop"));
    Files.writeString(Files.createDirectories(home.resolve(".config")).resolve("user-dirs.dirs"), "XDG_DESKTOP_DIR=\"$HOME/\"\n");
    createShortcuts(home);
    assertEquals(List.of(), names(home.resolve("Desktop")));
    assertTrue(Files.isRegularFile(root.resolve("main.fapp001")));
  }
  @Test void aLinkWithTheNameOfAShortcutFileStaysAsItIs() throws IOException{
    var desktop= Files.createDirectories(root.resolve("home").resolve("Desktop"));
    ManagerTest.link(desktop.resolve("main.fapp001"), root.resolve("gone.txt"));
    createShortcuts(root.resolve("home"));
    assertEquals(List.of("main.fapp001"), names(desktop));
    assertTrue(Files.isSymbolicLink(desktop.resolve("main.fapp001")));
    assertTrue(Files.notExists(root.resolve("gone.txt")));
  }
  @Test void aDesktopThatCanNotBeWrittenRefusesTheShortcutFile() throws IOException{
    var desktop= Files.createDirectories(root.resolve("home").resolve("Desktop"));
    var restore= ManagerTest.denying(desktop, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_EXECUTE), AclEntryPermission.ADD_FILE);
    try{ assertThrows(Refused.class, () -> createShortcuts(root.resolve("home"))); }
    finally{ restore.run(); }
    assertEquals(List.of(), names(desktop));
  }
  @Test void aProjectFolderThatCanNotBeListedIsRefused() throws IOException{
    var project= Files.createDirectories(root.resolve("hello"));
    var restore= ManagerTest.denying(Files.createDirectories(project.resolve("closed")), Set.of(), AclEntryPermission.LIST_DIRECTORY);
    var p= new World.Proj(Info.map(Map.of("path", Info.msg(Desk.tagged(project)), "kind", Info.msg("code"))));
    try{ Err.strCmp("[###]closed[###]", assertThrows(Refused.class, () -> new Deployed(null, root.resolve("manager")).packagesInfo(p)).getMessage()); }
    finally{ restore.run(); }
  }
  private static boolean held(Path lock){
    try (var ch= FileChannel.open(lock, StandardOpenOption.READ, StandardOpenOption.WRITE)){
      ch.tryLock().release();
      return false;
    }
    catch (OverlappingFileLockException _){ return true; }
    catch (IOException e){ throw new java.io.UncheckedIOException(e); }
  }
  @Test void theLocksOfTheMountedProjectsAreHeldOnlyWhileTheBodyRuns() throws IOException{
    var locks= Files.createDirectories(root.resolve("manager").resolve("locks"));
    var during= new java.util.ArrayList<Boolean>();
    new Deployed(null, root.resolve("manager")).locked(List.of(root.resolve("a"), root.resolve("b"), root.resolve("a")), () -> Fs.walk(locks, f -> f.filter(Files::isRegularFile).toList()).forEach(f -> during.add(held(f))));
    assertEquals(List.of(true, true), during);
    assertEquals(List.of(false, false), Fs.walk(locks, f -> f.filter(Files::isRegularFile).toList()).stream().map(DeployedTest::held).toList());
  }
  static final class Edits{
    public static void main(String[] args) throws IOException{
      try (var ch= FileChannel.open(Path.of(args[0]), StandardOpenOption.READ, StandardOpenOption.WRITE); var _= ch.lock()){
        System.out.println("locked");
        System.in.read();
      }
    }
  }
  @Test void aMountedProjectThatAMainEditsIsBusy() throws Exception{
    var locks= Files.createDirectories(root.resolve("manager").resolve("locks"));
    var deployed= new Deployed(null, root.resolve("manager"));
    deployed.locked(List.of(root.resolve("a")), () -> {});
    var file= Fs.walk(locks, f -> f.filter(Files::isRegularFile).toList()).getFirst();
    var locked= new CountDownLatch(1);
    var main= ChildJvm.start(List.of("-cp", System.getProperty("java.class.path"), Edits.class.getName(), file.toString()), _ -> locked.countDown());
    locked.await();
    Err.strCmp("The project at the path [###] is busy: a running main is changing its data.", assertThrows(Refused.class, () -> deployed.locked(List.of(root.resolve("b"), root.resolve("a")), () -> { throw new Error(); })).getMessage());
    main.kill();
    var ran= new CountDownLatch(1);
    deployed.locked(List.of(root.resolve("b"), root.resolve("a")), ran::countDown);
    assertEquals(0, ran.getCount());
  }
  static final class Compiles{
    public static void main(String[] args) throws InterruptedException{
      var root= Path.of(args[0]);
      var server= new Server(root);
      var p= new World.Proj(Info.map(Map.of("path", Info.msg(Desk.tagged(root.resolve("hello"))), "kind", Info.msg("data"))));
      var ended= new CountDownLatch(1);
      new Deployed(server, root.resolve("manager")).startCompile(p, bytes -> { System.out.writeBytes(bytes); return () -> false; }, ended::countDown);
      while (ended.getCount() != 0){ server.events.take().run(); }
    }
  }
  String compileOutput(String variable) throws IOException, InterruptedException{
    var app= root.resolve("app");
    var command= new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-ea", "-D"+JavacTool.appDirKey+"="+app, "-D"+JavacTool.launcherKey+"="+JavacTool.consoleKey,
      "-cp", System.getProperty("java.class.path"), Compiles.class.getName(), root.toString()).redirectError(ProcessBuilder.Redirect.DISCARD);
    command.environment().put(variable, "-Dhello=1");
    var compile= command.start();
    var res= new String(compile.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
    assertEquals(0, compile.waitFor());
    return res;
  }
  @Test void aGoodCompileHasNoOutputAlsoWhenTheEnvironmentHoldsJavaOptions() throws Exception{
    var mods= Path.of(CompileMain.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getParent();
    Fs.copyTree(mods, root.resolve("app").resolve(JavacTool.deployedModsDirName));
    Files.createDirectories(root.resolve("manager").resolve("locks"));
    var project= Files.createDirectories(root.resolve("hello"));
    Files.writeString(project.resolve("hello.fearless"), "\n");
    assertEquals("", compileOutput("HELLO"));
    assertEquals("Accepted data", ManagerTest.result(project));
    for (var v : List.of("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS")){ assertEquals("", compileOutput(v)); }
  }
  static final class Picks{
    public static void main(String[] args) throws Exception{
      Thread.setDefaultUncaughtExceptionHandler((_, e) -> System.out.println(e.getClass().getName()));
      var open= Message.of(Message.Verb.Run, new Message.Target.Name("hello"), "hello.Open");
      Dialogs.pick(Stream.of(args).map(a -> new World.Opener(Path.of(a), open)).toList(), _ -> {});
      SwingUtilities.invokeAndWait(() -> {});
    }
  }
  String pickWithNoScreen(Path... icons) throws InterruptedException{
    var output= new StringBuffer();
    var args= Stream.of("-Djava.awt.headless=true", "--enable-native-access=ALL-UNNAMED", "-D"+JavacTool.appDirKey+"="+root.resolve("app"), "-D"+JavacTool.launcherKey+"="+JavacTool.consoleKey, "-cp", System.getProperty("java.class.path"), Picks.class.getName());
    assertEquals(0, ChildJvm.start(Stream.concat(args, Stream.of(icons).map(Path::toString)).toList(), output::append).await());
    return output.toString().strip();
  }
  @Test void aBrokenIconDoesNotStopTheDialogThatAsksWhichMainOpensAFile() throws Exception{
    var icons= Files.createDirectories(root.resolve("app").resolve("stdLib").resolve("base").resolve("icons"));
    var good= icons.resolve("fearless.png");
    ImageIO.write(new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB), "png", good.toFile());
    Files.copy(good, icons.resolve("conflict.png"));
    var notAnImage= Files.write(root.resolve("not_an_image.png"), new byte[]{1, 2, 3});
    var cutShort= Files.write(root.resolve("cut_short.png"), Arrays.copyOf(Files.readAllBytes(good), 40));
    var brokenSvg= Files.writeString(root.resolve("broken.svg"), "<html/>");
    var noScreen= "java.awt.HeadlessException";
    assertEquals(noScreen, pickWithNoScreen(good, good));
    assertEquals(List.of(noScreen, noScreen, noScreen), List.of(pickWithNoScreen(good, notAnImage), pickWithNoScreen(good, cutShort), pickWithNoScreen(good, brokenSvg)));
  }
}
