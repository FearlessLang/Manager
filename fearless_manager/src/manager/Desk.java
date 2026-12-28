package manager;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.StreamSupport;

import coordinator.Coordinator;
import manager.Message.Base16;
import realSourceOracle.BuildWithZip;
import realSourceOracle.ZipLocator;
import tools.Fs;

final class Desk{
  static Path path(String tagged){ return TaggedText.readPath(tagged); }
  static Path path(Base16 b){ return path(b.typed()); }
  static String tagged(Path p){ return TaggedText.ofPath(p); }
  static String tagged(Base16 b){ return tagged(path(b)); }
  static Base16 base16(Path p){ return new Base16(TaggedText.base16(p)); }
  static Base16 base16(String tagged){ return base16(path(tagged)); }
  static boolean valid(Base16 b){
    try{ return path(b).isAbsolute(); }
    catch (RuntimeException _){ return false; }
  }
  /// On Windows, Java opens the file "a" when the last name of a path is "a.".
  private static boolean opensAnother(Path p){ return Fs.isWindows() && StreamSupport.stream(p.normalize().spliterator(), false).anyMatch(n -> n.toString().endsWith(".")); }
  static Optional<String> text(Path file){
    if (opensAnother(file)){ return Optional.empty(); }
    try{ return Optional.of(Files.readString(file)); }
    catch (IOException _){ return Optional.empty(); }
  }
  static boolean canonical(String tagged){
    try{
      var p= path(tagged);
      return p.isAbsolute() && p.equals(p.normalize()) && p.getFileName() != null && tagged(p).equals(tagged);
    }
    catch (RuntimeException _){ return false; }
  }
  static Optional<String> projectName(Path folder){
    if (opensAnother(folder) || !Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)){ return Optional.empty(); }
    List<String> files;
    try (var s= Files.list(folder)){ files = s.filter(f -> Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)).map(f -> f.getFileName().toString()).toList(); }
    catch (IOException _){ return Optional.empty(); }
    return projectName(BuildWithZip.zippedProject(folder).map(zip -> topFiles(folder, zip)).orElse(files));
  }
  private static List<String> topFiles(Path folder, Path zip){ return Coordinator.guarded(folder, () -> ZipLocator.entryNames(zip, List.of())).stream().filter(n -> !n.contains("/")).toList(); }
  private static Optional<String> projectName(List<String> files){
    var markers= files.stream().filter(n -> n.endsWith(".fearless") && n.chars().allMatch(c -> c >= 32 && c <= 126)).toList();
    if (markers.size() != 1){ return Optional.empty(); }
    return Optional.of(markers.getFirst().substring(0, markers.getFirst().length()-".fearless".length())).filter(Message::isProjectName);
  }
  static boolean sameOrInside(Path a, Path b){
    if (!Files.isDirectory(a, LinkOption.NOFOLLOW_LINKS) || !Files.isDirectory(b, LinkOption.NOFOLLOW_LINKS)){ return false; }
    try{
      for (var p= a.toRealPath(); p != null; p = p.getParent()){ if (Files.isSameFile(p, b)){ return true; } }
      return false;
    }
    catch (IOException _){ return false; }
  }
  static boolean folderTimeChanges(Path folder){ return Coordinator.guarded(folder, () -> probed(folder)); }
  private static boolean probed(Path folder){
    var out= folder.resolve(".fearless_out");
    var made= !Files.exists(out);
    Fs.ensureDir(out);
    var a= out.resolve("time_probe_a.txt");
    var b= out.resolve("time_probe_b.txt");
    Fs.rmTree(b);
    try{
      Files.write(a, new byte[0]);
      var before= Fs.lastModified(out);
      while (Fs.lastModified(a) <= before){
        Thread.sleep(2);
        Files.write(a, new byte[0]);
      }
      Files.write(b, new byte[0]);
      return Fs.lastModified(out) > before;
    }
    catch (IOException e){ throw new UncheckedIOException(e); }
    catch (InterruptedException e){ throw new Error(e); }
    finally{ Fs.rmTree(made ? out : a); Fs.rmTree(b); }
  }
  static void removeFearlessOut(Path folder){ Coordinator.guarded(folder, () -> { Fs.rmTree(folder.resolve(".fearless_out")); return 0; }); }
}
