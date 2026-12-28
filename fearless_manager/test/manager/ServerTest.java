package manager;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import tools.Fs;
import utils.Err;

class ServerTest{
  static{ Err.setUp(org.opentest4j.AssertionFailedError.class, org.junit.jupiter.api.Assertions::assertEquals, org.junit.jupiter.api.Assertions::assertTrue); }
  @TempDir Path root;
  Path program() throws IOException{
    var built= Path.of(System.getProperty("fearlessMessage"));
    var res= Files.createDirectories(root.resolve("programs")).resolve(built.getFileName());
    return Files.exists(res) ? res : Files.copy(built, res);
  }
  Process start(String message) throws IOException{ return new ProcessBuilder(program().toString(), message).start(); }
  String send(String message) throws IOException, InterruptedException{
    var p= start(message);
    var out= new String(p.getInputStream().readAllBytes(), UTF_8);
    assertTrue(p.waitFor(10, TimeUnit.SECONDS));
    return out.replace('\0', '#');
  }
  static void until(BooleanSupplier ok) throws InterruptedException{
    for (var i= 0; !ok.getAsBoolean(); i += 1){ assertTrue(i < 500); Thread.sleep(20); }
  }
  boolean singleLock(){
    try (var s= Files.list(root.resolve("manager"))){ return s.anyMatch(f -> f.getFileName().toString().startsWith("single_manager_at_")); }
    catch (IOException e){ throw new java.io.UncheckedIOException(e); }
  }
  static void main(String[] args) throws Exception{
    var test= new ManagerTest();
    test.root = Path.of(args[0]);
    new Server(test.root).run(_ -> test.new Fake());
    System.exit(0);
  }
  Process manager() throws IOException{
    var jvm= Path.of(System.getProperty("java.home"), "bin", "java").toString();
    return new ProcessBuilder(jvm, "-ea", "-cp", System.getProperty("java.class.path"), ServerTest.class.getName(), root.toString()).inheritIO().start();
  }
  List<String> lockFiles() throws IOException{
    try (var s= Files.list(root.resolve("manager"))){ return s.map(f -> f.getFileName().toString()).filter(n -> n.endsWith(".lock")).toList(); }
  }
  @Test void quitIsAnsweredBeforeFearlessManagerEnds() throws Exception{
    Files.createDirectories(root.resolve("fearless_projects"));
    for (var i= 0; i < 10; i += 1){
      var manager= manager();
      until(() -> Files.isDirectory(root.resolve("manager")) && singleLock());
      assertEquals("#Applied\n#", send("Quit"));
      assertEquals(0, manager.waitFor());
    }
  }
  @Test void ofTheFearlessManagersStartedAtOnceInAFolderWithNoLockFileOneIsTheSingleManager() throws Exception{
    Files.createDirectories(root.resolve("fearless_projects"));
    var first= manager();
    until(() -> Files.isDirectory(root.resolve("manager")) && singleLock());
    assertEquals("#Applied\n#", send("Quit"));
    assertEquals(0, first.waitFor());
    Files.delete(root.resolve("manager").resolve("no_manager.lock"));
    var managers= new ArrayList<Process>();
    for (var i= 0; i < 6; i += 1){ managers.add(manager()); }
    until(() -> singleLock() && managers.stream().filter(Process::isAlive).count() == 1);
    assertEquals(1, lockFiles().size());
    assertEquals("#Applied\n#", send("Quit"));
    for (var m : managers){ assertTrue(m.waitFor(10, TimeUnit.SECONDS)); }
    assertEquals(List.of("no_manager.lock"), lockFiles());
  }
  @Test void aManagerFolderDeletedAndCreatedAgainEndsTheSingleManager() throws Exception{
    var test= new ManagerTest();
    test.root = root;
    var server= new Server(root);
    var ended= CompletableFuture.runAsync(() -> { try{ server.run(_ -> test.new Fake()); } catch (Exception e){ throw new Error(e); } });
    until(() -> server.manager != null && server.manager.queue.isEmpty() && singleLock());
    Fs.rmTree(root.resolve("manager"));
    Files.createDirectories(root.resolve("manager"));
    ended.get(10, TimeUnit.SECONDS);
  }
  @Test void aFolderAtTheManagerPathWithNoLockFileBecomesAManagerFolder() throws Exception{
    Files.createDirectories(root.resolve("fearless_projects"));
    Files.createDirectories(root.resolve("manager"));
    var test= new ManagerTest();
    test.root = root;
    var server= new Server(root);
    var ended= CompletableFuture.runAsync(() -> { try{ server.run(_ -> test.new Fake()); } catch (Exception e){ throw new Error(e); } });
    until(() -> server.manager != null && server.manager.queue.isEmpty() && singleLock());
    var folders= List.of(Files.isDirectory(root.resolve("manager").resolve("icons")), Files.isDirectory(root.resolve("manager").resolve("locks")));
    assertEquals("#Applied\n#", send("Quit"));
    ended.get(10, TimeUnit.SECONDS);
    assertEquals(List.of(true, true), folders);
  }
  final class Running{
    final ManagerTest.Fake fake;
    final Server server= new Server(root);
    final CompletableFuture<Void> ended;
    Running() throws Exception{
      var test= new ManagerTest();
      test.root = root;
      fake = test.new Fake();
      Files.createDirectories(root.resolve("fearless_projects"));
      ended = CompletableFuture.runAsync(() -> { try{ server.run(_ -> fake); } catch (Exception e){ throw new Error(e); } });
      until(() -> server.manager != null && server.manager.queue.isEmpty() && singleLock());
    }
    void quits() throws Exception{
      assertEquals("#Applied\n#", send("Quit"));
      ended.get(10, TimeUnit.SECONDS);
    }
  }
  @Test void aMessageThatArrivesWhileQuitWaitsIsRefused() throws Exception{
    var r= new Running();
    var late= new ArrayList<Process>();
    r.fake.ending = () -> Fs.ofV(() -> {
      late.add(start("Names"));
      while (r.server.events.isEmpty()){ Thread.onSpinWait(); }
    });
    r.quits();
    assertEquals("\0Refused\n\0The Fearless manager is quitting.", new String(late.getFirst().getInputStream().readAllBytes(), UTF_8));
  }
  @Test void aProjectFolderThatIsGoneWhenTheManagerStartsDoesNotForgetTheOtherProjects() throws Exception{
    var before= new Running();
    for (var name : List.of("hello", "gone")){
      var folder= Files.createDirectories(root.resolve(name));
      Files.writeString(folder.resolve(name+".fearless"), "\n");
      assertEquals("#Applied\n#", send("Register "+Desk.base16(folder).typed()));
    }
    before.quits();
    Fs.rmTree(root.resolve("gone"));
    var after= new Running();
    var names= send("Names");
    after.quits();
    Err.strCmp("#Applied\n#{\"available\":{\"hello\":[###]},\"busy\":null}", names);
  }
  final class Flood{
    final Running r= new Running();
    final Process follower;
    final ManagerTest.Started main;
    final BooleanSupplier behind;
    Flood() throws Exception{
      var hello= Files.createDirectories(root.resolve("hello"));
      Files.writeString(hello.resolve("hello.fearless"), "\n");
      send("Register "+Desk.base16(hello).typed());
      send("Kind Name(hello) code");
      follower = start("Follow Name(hello)");
      until(() -> r.server.manager.followers.size() == 1);
      send("Run Name(hello) hello.Main NoFile");
      main = r.fake.started.getLast();
      var printed= new CompletableFuture<BooleanSupplier>();
      r.server.post(() -> printed.complete(main.prints("x".repeat(100_000_000))));
      behind = printed.get(10, TimeUnit.SECONDS);
      Thread.sleep(500);
      assertTrue(behind.getAsBoolean());
    }
    void goesOn() throws Exception{
      until(() -> !behind.getAsBoolean());
      follower.destroyForcibly();
      r.server.post(main.ended);
      r.quits();
    }
  }
  @Test void aMainWaitsUntilItsFollowerReads() throws Exception{
    var f= new Flood();
    f.follower.getInputStream().readNBytes(100_000_000);
    f.goesOn();
  }
  @Test void aMainDoesNotWaitForAFollowerThatEnded() throws Exception{
    var f= new Flood();
    f.follower.destroyForcibly();
    f.goesOn();
  }
  @Test void aTerminateIsAnsweredWhileAFollowerDoesNotRead() throws Exception{
    var f= new Flood();
    assertEquals("#Applied\n#", send("Terminate Name(hello)"));
    f.follower.destroyForcibly();
    f.goesOn();
  }
  @Test void theTwoProgramsTalk() throws Exception{
    var test= new ManagerTest();
    test.root = root;
    var fake= test.new Fake();
    var server= new Server(root);
    var ended= CompletableFuture.runAsync(() -> { try{ server.run(_ -> fake); } catch (Exception e){ throw new Error(e); } });
    until(() -> server.manager != null && server.manager.queue.isEmpty() && singleLock());
    Files.createDirectories(root.resolve("fearless_projects"));
    var hello= Files.createDirectories(root.resolve("hello"));
    Files.writeString(hello.resolve("hello.fearless"), "\n");
    assertEquals("#Applied\n#", send("Register "+Desk.base16(hello).typed()));
    assertEquals("#Applied\n#", send("Kind Name(hello) code"));
    assertEquals("#Refused\n#The text sent to the Fearless manager is not a Message.", send("Hello"));
    var follower= start("Follow Name(hello)");
    until(() -> server.manager.followers.size() == 1);
    assertEquals("#Applied\n#", send("Run Name(hello) hello.Main NoFile"));
    var main= fake.started.getLast();
    server.post(() -> main.prints("out\0put\n"));
    var expected= "\0Applied\n\0\0Run Full(hello "+Desk.base16(hello).typed()+") hello.Main NoFile\n\0out\0\0put\n";
    assertEquals(expected, new String(follower.getInputStream().readNBytes(expected.getBytes(UTF_8).length), UTF_8));
    follower.destroyForcibly();
    until(() -> server.manager.followers.isEmpty());
    assertFalse(main.terminated);
    var quit= start("Quit");
    until(() -> main.terminated);
    server.post(main.ended);
    assertEquals("\0Applied\n\0", new String(quit.getInputStream().readAllBytes(), UTF_8));
    ended.get(10, TimeUnit.SECONDS);
    assertTrue(Files.exists(root.resolve("manager").resolve("no_manager.lock")));
    assertEquals("#Applied\n#", send("Quit"));
  }
}
