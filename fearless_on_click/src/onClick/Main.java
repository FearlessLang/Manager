package onClick;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.awt.Desktop;
import java.awt.GridLayout;
import java.awt.Image;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Pattern;

import javax.imageio.ImageIO;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;

import fileAssociations.Reconciliator;
import tools.Fs;
import tools.PathBytes;
import utils.Bug;
import utils.Range;

/// The Stories of designs/manager/FearlessOnClick.
public final class Main{
  public record Opener(Path icon, String message){}
  private static final Pattern projectFile= Pattern.compile("(?!(?:con|prn|aux|nul|com[1-9]|lpt[1-9])\\.)[a-z_][a-z0-9_]{0,189}\\.fearless");
  public static Path program= Path.of(ProcessHandle.current().info().command().orElseThrow());
  public static Function<String,Path> sibling= name -> program.resolveSibling(name+(Fs.isWindows() ? ".exe" : ""));
  public static Consumer<String> show= text -> JOptionPane.showMessageDialog(null, text, "Fearless", JOptionPane.PLAIN_MESSAGE);
  public static BiPredicate<String,String> allows= Main::askAllows;
  public static Function<List<Opener>,Optional<Opener>> pick= Main::askPick;
  public static void main(String[] args){
    try{ run(args); }
    catch (Reconciliator.Failed e){ show.accept(e.getMessage()); }
    System.exit(0);
  }
  public static void run(String[] args){
    if (args.length == 2 && args[0].equals("Reconcile")){ reconcile(path(args[1])); return; }
    if (args.length == 1 && args[0].equals("HoldsFearless")){ System.out.print(Reconciliator.holds(program, "fearless")); System.out.flush(); return; }
    if (args.length == 1 && args[0].equals("FearlessCommandOpened")){ openedByEvent(); return; }
    for (int i : Range.of(0, args.length)){ opened(PathBytes.arg(args, i).toAbsolutePath().normalize()); }
  }
  private static void reconcile(Path fallback){
    var icons= new LinkedHashMap<String,Path>();
    info(send("Extensions")).entries().forEach((extension, icon) -> icons.put(extension, path(icon.text())));
    Reconciliator.reconcile(program, icons.get("fearless"), icons, fallback, allows, Main::quitCopy);
  }
  private static void quitCopy(Path copy){
    var message= copy.resolveSibling(sibling.apply("fearlessMessage").getFileName());
    if (Files.isRegularFile(message)){ ended(start(message, "Quit")); }
  }
  public static void opened(Path file){
    if (projectFile.matcher(file.getFileName().toString()).matches()){ send("Register "+base16(file.getParent())); return; }
    var openers= info(send("Openers "+base16(file))).es().stream().map(o -> new Opener(path(o.get("icon").text()), o.get("message").text())).toList();
    if (openers.isEmpty()){ show.accept("No main of a registered fearless project opens the file\n"+file); return; }
    (openers.size() == 1 ? Optional.of(openers.getFirst()) : pick.apply(openers)).ifPresent(o -> send(o.message()));
  }
  /// The desk gives the files to open in an event.
  private static void openedByEvent(){
    var done= new CompletableFuture<Void>();
    Desktop.getDesktop().setOpenFileHandler(e -> {
      try{ e.getFiles().forEach(f -> opened(f.toPath().toAbsolutePath().normalize())); }
      catch (Reconciliator.Failed f){ show.accept(f.getMessage()); }
      done.complete(null);
    });
    try{ done.get(10, TimeUnit.SECONDS); }
    catch (TimeoutException _){}
    catch (InterruptedException | ExecutionException e){ throw Bug.of(e); }
  }
  private static Info info(String text){ return Info.parse(text).orElseThrow(() -> new Reconciliator.Failed("The answer of fearlessMessage is not an Info:\n"+text)); }
  private static Process start(Path message, String argument){
    try{ return new ProcessBuilder(message.toString(), argument).start(); }
    catch (IOException e){ throw new UncheckedIOException(e); }
  }
  private static byte[] ended(Process p){
    try{ return p.getInputStream().readAllBytes(); }
    catch (IOException e){ throw new UncheckedIOException(e); }
  }
  /// The text after the word "Applied\n" of the answer of fearlessMessage.
  public static String send(String message){
    var p= start(sibling.apply("fearlessMessage"), message);
    var out= new String(ended(p), UTF_8);
    var end= out.startsWith("\0") ? out.indexOf('\0', 1) : -1;
    if (end < 0){ throw new Reconciliator.Failed("The program fearlessMessage printed no answer.\n"+new String(Fs.of(p.getErrorStream()::readAllBytes), UTF_8).strip()); }
    var text= out.substring(end+1).replace("\0\0", "\0");
    if (!out.substring(1, end).equals("Applied\n")){ throw new Reconciliator.Failed(text); }
    return text;
  }
  private static byte[] units(Path p){
    if (!Fs.isWindows()){ return PathBytes.of(p); }
    var s= p.toString();
    var res= new byte[s.length()*2];
    for (int i : Range.of(0, s.length())){ res[2*i] = (byte)s.charAt(i); res[2*i+1] = (byte)(s.charAt(i) >> 8); }
    return res;
  }
  static String base16(Path p){ return "Base16:"+HexFormat.of().withUpperCase().formatHex(units(p)); }
  static Path path(String base16){
    assert base16.startsWith("Base16:");
    var units= HexFormat.of().parseHex(base16.substring("Base16:".length()));
    if (!Fs.isWindows()){ return PathBytes.path(units); }
    var res= new StringBuilder();
    for (int i= 0; i < units.length; i += 2){ res.append((char)((units[i] & 0xFF) | (units[i+1] & 0xFF) << 8)); }
    return Path.of(res.toString());
  }
  private static boolean askAllows(String extension, String holder){
    var question= "The desktop opens the files with the extension \""+extension+"\" with \""+holder+"\".\n"
      +"A registered fearless project asks to open those files.\n"
      +"Let the desktop open the files with the extension \""+extension+"\" with Fearless?";
    return JOptionPane.showConfirmDialog(null, question, "Fearless", JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION;
  }
  private static Optional<Opener> askPick(List<Opener> openers){
    var picked= new ArrayList<Opener>();
    var panel= new JPanel(new GridLayout(0, 1, 0, 4));
    for (var o : openers){
      var image= Fs.of(() -> ImageIO.read(o.icon().toFile())).getScaledInstance(32, 32, Image.SCALE_SMOOTH);
      var button= new JButton(o.message(), new ImageIcon(image));
      button.setHorizontalAlignment(SwingConstants.LEFT);
      button.addActionListener(_ -> { picked.add(o); SwingUtilities.getWindowAncestor(button).dispose(); });
      panel.add(button);
    }
    JOptionPane.showOptionDialog(null, panel, "Fearless", JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, new Object[]{}, null);
    return picked.isEmpty() ? Optional.empty() : Optional.of(picked.getFirst());
  }
}
