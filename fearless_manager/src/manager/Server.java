package manager;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.Function;
import java.util.regex.Pattern;

import manager.Message.Target;
import manager.Message.Verb;

/// The start of fearlessManager, the lock of the managerFolder and the connections; every Story runs on the thread of run.
public final class Server{
  private static final Pattern lockFile= Pattern.compile("no_manager\\.lock|candidate_manager\\.lock|single_manager_at_[1-9][0-9]*\\.lock");
  private final Path root;
  private final Path folder;
  private final LinkedBlockingQueue<Runnable> events= new LinkedBlockingQueue<>();
  private final ConcurrentHashMap<Thread,LinkedBlockingQueue<Optional<byte[]>>> writers= new ConcurrentHashMap<>();
  private FileChannel lock;
  private Path locked;
  private ServerSocket listener;
  volatile Manager manager;
  public Server(Path root){ this.root= root; folder= root.resolve("manager"); }
  public void post(Runnable event){ events.add(event); }
  private static List<Path> lockFiles(Path folder) throws IOException{
    try (var s= Files.list(folder)){ return s.filter(f -> lockFile.matcher(f.getFileName().toString()).matches()).toList(); }
  }
  /// false when another fearlessManager is, or is becoming, the single manager
  private boolean takeNoManagerLock() throws IOException, InterruptedException{
    while (true){
      if (!Files.exists(folder)){ return create(); }
      var files= lockFiles(folder);
      if (files.isEmpty()){
        if (createLocked()){ return true; }
        continue;
      }
      var taken= new java.util.ArrayList<FileChannel>();
      Optional<Path> held= Optional.empty();
      for (var f : files){
        var channel= FileChannel.open(f, WRITE);
        if (channel.tryLock() != null){ taken.add(channel); continue; }
        channel.close();
        held = Optional.of(f);
      }
      if (held.isEmpty()){
        for (var i= 1; i < files.size(); i += 1){ Files.delete(files.get(i)); taken.get(i).close(); }
        lock = taken.getFirst();
        locked = Files.move(files.getFirst(), folder.resolve("no_manager.lock"));
        return true;
      }
      for (var channel : taken){ channel.close(); }
      if (!held.get().getFileName().toString().equals("no_manager.lock")){ return false; }
      Thread.sleep(50);
    }
  }
  private boolean create() throws IOException{
    var fresh= folder.resolveSibling("manager_"+UUID.randomUUID()+".tmp");
    Files.createDirectories(fresh.resolve("icons"));
    Files.createDirectories(fresh.resolve("locks"));
    Files.write(fresh.resolve("projects.info"), new byte[0]);
    Files.write(fresh.resolve("no_manager.lock"), new byte[0]);
    try{ Files.move(fresh, folder); }
    catch (FileAlreadyExistsException | DirectoryNotEmptyException _){ tools.Fs.rmTree(fresh); return false; }
    lock = FileChannel.open(folder.resolve("no_manager.lock"), WRITE);
    locked = folder.resolve("no_manager.lock");
    if (lock.tryLock() != null){ return true; }
    lock.close();
    return false;
  }
  private boolean createLocked() throws IOException{
    var fresh= folder.resolve(UUID.randomUUID()+".tmp");
    var channel= FileChannel.open(fresh, CREATE, WRITE);
    channel.lock();
    try{ locked = named(fresh, folder.resolve("no_manager.lock")); }
    catch (FileAlreadyExistsException _){ channel.close(); Files.delete(fresh); return false; }
    lock = channel;
    return true;
  }
  /// On Linux and macOS a rename replaces a file that has the new name; a second name of the same file is refused instead, and the lock is of the file, under each of its names.
  private static Path named(Path from, Path to) throws IOException{
    if (tools.Fs.isWindows()){ return Files.move(from, to); }
    Files.createLink(to, from);
    Files.delete(from);
    return to;
  }
  private void rename(String name){
    try{ if (Files.exists(locked)){ locked = Files.move(locked, folder.resolve(name)); } }
    catch (IOException e){ throw new UncheckedIOException(e); }
  }
  private void onQuit(){
    rename("no_manager.lock");
    try{ listener.close(); }
    catch (IOException e){ throw new UncheckedIOException(e); }
  }
  public void run(Function<Server,World> world) throws IOException, InterruptedException{
    if (!takeNoManagerLock()){ return; }
    rename("candidate_manager.lock");
    var w= world.apply(this);
    var m= new Manager(w, folder, this::onQuit);
    manager = m;
    load(m);
    if (!w.thisVersionHoldsFearless()){ m.removeCaches(); }
    listener = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
    rename("single_manager_at_"+listener.getLocalPort()+".lock");
    Thread.ofPlatform().daemon().start(() -> accept(m));
    Thread.ofPlatform().daemon().start(() -> watchFolder(m));
    w.startReconcile();
    m.drain();
    while (!m.quit){ events.take().run(); }
    answered();
    lock.close();
  }
  /// The end of fearlessManager ends the writing threads: every connection is closed first, and each writing thread gets up to ten seconds, all together, to write the answers it has.
  private void answered() throws InterruptedException{
    var writing= List.copyOf(writers.entrySet());
    writing.forEach(w -> w.getValue().add(Optional.empty()));
    var end= System.nanoTime() + 10_000_000_000L;
    for (var w : writing){ w.getKey().join(Duration.ofNanos(Math.max(1, end - System.nanoTime()))); }
  }
  private void load(Manager m) throws IOException{
    var info= Desk.text(folder.resolve("projects.info")).flatMap(Info::parse);
    try{ m.editMetadata(info.orElseThrow(() -> new Refused(""))); }
    catch (Refused _){
      var gui= Info.map(Map.of("path", Info.msg(Desk.tagged(root.resolve("fearless_projects").resolve("manager_gui"))), "kind", Info.msg("code"), "mounts", Info.empty,
        "attenuators", Info.map(Map.of("manager_gui.ManagerGui", Info.list(List.of(Info.msg("base.FullAccessAttenuator")))))));
      m.queued(Message.editMetadata(Info.list(List.of(gui))), Message.of(Verb.Compile, new Target.Name("manager_gui")));
    }
  }
  private void watchFolder(Manager m){
    try{
      while (Files.exists(folder)){ Thread.sleep(1000); }
      post(() -> { m.queued(Message.of(Verb.Quit)); m.drain(); });
    }
    catch (InterruptedException e){ throw new Error(e); }
  }
  private void accept(Manager m){
    while (true){
      try{
        var socket= listener.accept();
        Thread.ofPlatform().daemon().start(() -> serve(m, socket));
      }
      catch (IOException _){ return; }
    }
  }
  /// The bytes for one connection are written by a thread of that connection: a program that stops reading its answer stops only that thread.
  /// An answer on a connection that is closed at the other end is lost.
  private void write(Socket socket, LinkedBlockingQueue<Optional<byte[]>> outgoing){
    try (socket){
      for (var bytes= outgoing.take(); bytes.isPresent(); bytes = outgoing.take()){
        socket.getOutputStream().write(bytes.get());
        socket.getOutputStream().flush();
      }
    }
    catch (IOException _){}
    catch (InterruptedException e){ throw new Error(e); }
    finally{ writers.remove(Thread.currentThread()); }
  }
  private void serve(Manager m, Socket socket){
    var outgoing= new LinkedBlockingQueue<Optional<byte[]>>();
    var writer= Thread.ofPlatform().daemon().unstarted(() -> write(socket, outgoing));
    writers.put(writer, outgoing);
    writer.start();
    var connection= new Manager.Connection(){
      public void send(byte[] bytes){ outgoing.add(Optional.of(bytes)); }
      public void close(){ outgoing.add(Optional.empty()); }
    };
    try{
      var text= new ByteArrayOutputStream();
      var in= socket.getInputStream();
      var b= in.read();
      for (; b > 0; b = in.read()){ text.write(b); }
      if (b == 0){ post(() -> m.receive(text.toString(UTF_8), connection)); }
      while (in.read() >= 0){}
    }
    catch (IOException _){}
    post(() -> m.closed(connection));
  }
}
