package manager;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.regex.Pattern;

import manager.Message.Base16;
import tools.Fs;

final class Desk{
  private static final Pattern projectName= Pattern.compile("(?!(?:con|prn|aux|nul|com[1-9]|lpt[1-9])$)[a-z_][a-z0-9_]{0,190}");
  static Path path(String tagged){ return TaggedText.readPath(tagged, IllegalArgumentException::new); }
  static Path path(Base16 b){ return path(b.typed()); }
  static String tagged(Path p){ return TaggedText.ofPath(p); }
  static String tagged(Base16 b){ return tagged(path(b)); }
  static Base16 base16(Path p){ return new Base16(TaggedText.base16(p).substring("Base16:".length())); }
  static Base16 base16(String tagged){ return base16(path(tagged)); }
  /// A Base16 of a Message encodes an absolute path of this desk.
  static boolean valid(Base16 b){
    try{ return path(b).isAbsolute(); }
    catch (RuntimeException _){ return false; }
  }
  /// The text of a file; empty when the file can not be read as text.
  static Optional<String> text(Path file){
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
    if (!Files.isDirectory(folder)){ return Optional.empty(); }
    try (var s= Files.list(folder)){
      var markers= s.filter(Files::isRegularFile).map(f -> f.getFileName().toString()).filter(n -> n.endsWith(".fearless")).toList();
      if (markers.size() != 1){ return Optional.empty(); }
      var name= markers.getFirst().substring(0, markers.getFirst().length()-".fearless".length());
      return Optional.of(name).filter(n -> projectName.matcher(n).matches());
    }
    catch (IOException e){ throw new UncheckedIOException(e); }
  }
  static boolean sameOrInside(Path a, Path b){ return real(a).startsWith(real(b)); }
  private static Path real(Path p){
    try{ return p.toRealPath(); }
    catch (IOException _){ return p.toAbsolutePath().normalize(); }
  }
  /// The probe adds files to the folder .fearless_out: a file added to the folder of the project would make that project changed.
  static boolean folderTimeChanges(Path folder){
    var out= folder.resolve(".fearless_out");
    var made= !Files.exists(out);
    Fs.ensureDir(out);
    var a= out.resolve("time_probe_a.txt");
    var b= out.resolve("time_probe_b.txt");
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
  static void removeFearlessOut(Path folder){ Fs.rmTree(folder.resolve(".fearless_out")); }
}
