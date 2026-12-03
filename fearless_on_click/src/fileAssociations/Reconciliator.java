package fileAssociations;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.Consumer;

import tools.Fs;
import utils.Bug;
import utils.Join;

/// The Reconciliator of designs/manager: the program is the one identity, and no extension that the program holds is released.
public final class Reconciliator{
  @SuppressWarnings("serial") public static final class Failed extends RuntimeException{ public Failed(String text){ super(text); } }
  public static String identity= "fearlessOnClick";
  /// programIcon: the file of the image of the program.
  /// icons: each extension, without its dot, to the file of its image.
  /// fallback: the file of the image of the extensions that the program holds and icons does not name.
  /// allows: the person, asked with an extension without its dot and the name of the program that holds it, lets the program take that extension.
  public static void reconcile(Path program, Path programIcon, Map<String,Path> icons, Path fallback, BiPredicate<String,String> allows, Consumer<Path> replaced){
    FileAssociations.locked(() -> reconcileLocked(program, programIcon, icons, fallback, allows, replaced));
  }
  public static boolean holds(Path program, String extension){
    var held= identity.equals(FileAssociations.holders(List.of("."+extension)).get("."+extension));
    return held && FileAssociations.commandOf(identity).filter(program::equals).isPresent();
  }
  private static void reconcileLocked(Path program, Path programIcon, Map<String,Path> icons, Path fallback, BiPredicate<String,String> allows, Consumer<Path> replaced){
    var names= icons.keySet().stream().map(e -> "."+e).toList();
    var holders= FileAssociations.holders(names);
    var foreign= names.stream().filter(e -> !holders.getOrDefault(e, identity).equals(identity)).toList();
    var refused= foreign.stream().filter(e -> Icon.system(e) && !allows.test(e.substring(1), holders.get(e))).toList();
    var declared= FileAssociations.declared(identity);
    var kept= FileAssociations.holders(declared);
    var images= new LinkedHashMap<String,Path>();
    declared.stream().filter(e -> identity.equals(kept.get(e))).forEach(e -> images.put(e, fallback));
    names.stream().filter(e -> !refused.contains(e)).forEach(e -> images.put(e, icons.get(e.substring(1))));
    var icos= new HashMap<Path,Path>();
    var extensions= images.entrySet().stream().map(e -> new Icon(e.getKey(), icos.computeIfAbsent(e.getValue(), Reconciliator::ico), e.getValue())).toList();
    FileAssociations._reconcile(identity, "Fearless", identity::equals, program, extensions, foreign.stream().filter(e -> !refused.contains(e)).toList(),
      programIcon, replaced, Bug::of, Reconciliator::notOurs, Reconciliator::notTaken, Reconciliator::notWritable, Reconciliator::halfDone);
  }
  /// Windows shows the icon of an extension from an ico file: the ico file of an image is in lockFolder, named by the hash of the bytes of that image.
  private static Path ico(Path png){
    if (!Fs.isWindows()){ return png; }
    var res= FileAssociations.lockFolder.resolve("fearlessIcons").resolve(sha256(Fs.of(() -> Files.readAllBytes(png)))+".ico");
    Fs.ensureDir(res.getParent());
    Ico.fromPng(png, res);
    return res;
  }
  private static String sha256(byte[] bytes){
    try{ return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
    catch (NoSuchAlgorithmException e){ throw Bug.of(e); }
  }
  private static String listed(Map<String,String> held, String between){
    return Join.of(held.entrySet().stream().map(e -> "  \""+e.getKey()+"\""+between+e.getValue().replace("\n", "\n    ")), "", "\n", "");
  }
  private static Failed notOurs(Map<String,String> held){
    return new Failed("""
Fearless needs the desktop to open the files with the extensions listed below with Fearless.
The desktop opens those files with other programs:
"""+listed(held, " is opened with "));
  }
  private static Failed notTaken(Map<String,String> blocked){
    return new Failed("""
Fearless needs the desktop to open the files with the extensions listed below with Fearless.
The desktop does not let Fearless change the program opening those files:
"""+listed(blocked, " needs a change of\n    "));
  }
  private static Failed notWritable(String reported){
    return new Failed("""
Fearless cannot become the program that opens Fearless projects and the
other kinds of file it registers.

What Fearless would need to write, or remove, is not yours to change.

What stood in the way:
"""+reported);
  }
  private static Failed halfDone(String reported){
    return new Failed("""
Fearless could not finish changing which programs open the kinds of file
it registers.

A step failed, and the steps before it may have changed your system:
which program opens Fearless projects, and the other kinds of file
Fearless registers, may now be wrong. The next start of Fearless does
these changes again.

What failed:
"""+reported);
  }
}
