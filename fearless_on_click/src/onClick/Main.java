package onClick;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.awt.Desktop;
import java.awt.GridLayout;
import java.awt.Image;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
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
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Pattern;

import javax.imageio.ImageIO;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;

import fileAssociations.FileAssociations;
import fileAssociations.Reconciliator;
import tools.Fs;
import tools.PathBytes;
import utils.Bug;
import utils.Range;

/// The Stories of designs/manager/FearlessOnClick.
public final class Main{
  public record Opener(Path icon, String message){}
  private static final Pattern projectFile= Pattern.compile("(?!(?:con|prn|aux|nul|com[1-9]|lpt[1-9])\\.)[a-z_][a-z0-9_]{0,190}\\.fearless");
  private static final Path program= Path.of(ProcessHandle.current().info().command().orElseThrow());
  public static Function<String,Path> sibling= name -> program.resolveSibling(name+(Fs.isWindows() ? ".exe" : ""));
  public static Consumer<String> show= text -> JOptionPane.showMessageDialog(Top.frame, text, "Fearless", JOptionPane.PLAIN_MESSAGE);
  public static Function<List<Opener>,Optional<Opener>> pick= Main::askPick;
  /// A dialog of a program that the desk or fearlessManager started has no window of its own to stay over: this window keeps each dialog in front, and in the list of the open windows.
  private static final class Top{
    static final JFrame frame= frame();
    private static JFrame frame(){
      var res= new JFrame("Fearless");
      res.setUndecorated(true);
      res.setAlwaysOnTop(true);
      res.setLocationRelativeTo(null);
      res.setVisible(true);
      return res;
    }
  }
  /// On macOS a program that loads the toolkit takes the front and an icon in the Dock, also with no window: the reconcile, which no person started, stays out of the Dock.
  public static void main(String[] args){
    if (args.length == 2 && args[0].equals("Reconcile")){ System.setProperty("apple.awt.UIElement", "true"); }
    try{ run(args); }
    catch (RuntimeException | Error e){ show.accept(crash(e)); }
    System.exit(0);
  }
  private static String crash(Throwable t){
    var text= new StringWriter();
    t.printStackTrace(new PrintWriter(text));
    return "fearlessOnClick crashed: this is a Fearless bug.\n"+text;
  }
  static void run(String[] args){
    if (args.length == 2 && args[0].equals("Reconcile")){ shown(() -> reconcile(path(args[1]))); return; }
    if (args.length == 1 && args[0].equals("FearlessCommandOpened")){ openedByEvent(); return; }
    for (int i : Range.of(0, args.length)){ shown(() -> opened(PathBytes.arg(args, i).toAbsolutePath().normalize())); }
  }
  /// The Error of a Story is shown, and the Story of the next file goes on.
  private static void shown(Runnable story){
    try{ story.run(); }
    catch (Reconciliator.Failed e){ show.accept(e.getMessage()); }
  }
  private static void reconcile(Path fallback){
    var icons= new LinkedHashMap<String,Path>();
    info(send("Extensions")).entries().forEach((extension, icon) -> icons.put(extension, path(icon.text())));
    FileAssociations.commandOf(Reconciliator.identity).filter(Main::otherCopy).ifPresent(copy -> ended(start(copy.resolveSibling(sibling.apply("fearlessMessage").getFileName()), "Quit")));
    Reconciliator.reconcile(program, icons.get("fearless"), icons, fallback, Main::askAllows);
  }
  private static boolean otherCopy(Path copy){
    return !copy.equals(program) && copy.getFileName().equals(program.getFileName()) && Files.isRegularFile(copy.resolveSibling(sibling.apply("fearlessMessage").getFileName()));
  }
  public static void opened(Path file){
    if (projectFile.matcher(file.getFileName().toString()).matches()){ send("Register "+base16(file.getParent())); return; }
    var openers= info(send("Openers "+base16(file))).es().stream().map(o -> new Opener(path(o.get("icon").text()), o.get("message").text())).toList();
    if (openers.isEmpty()){ show.accept("No main of a registered fearless project opens the file\n"+file); return; }
    (openers.size() == 1 ? Optional.of(openers.getFirst()) : pick.apply(openers)).ifPresent(o -> send(o.message()));
  }
  /// The desk gives the files to open in an event. With no event in ten seconds, this program ends; the Stories of an event that arrived run to their end.
  private static void openedByEvent(){
    var arrived= new CompletableFuture<Void>();
    var done= new CompletableFuture<Void>();
    Desktop.getDesktop().setOpenFileHandler(e -> openedByEvent(e.getFiles().stream().map(f -> f.toPath().toAbsolutePath().normalize()).toList(), arrived, done));
    try{
      arrived.get(10, TimeUnit.SECONDS);
      done.get();
    }
    catch (TimeoutException _){}
    catch (InterruptedException | ExecutionException e){ throw Bug.of(e); }
  }
  private static void openedByEvent(List<Path> files, CompletableFuture<Void> arrived, CompletableFuture<Void> done){
    arrived.complete(null);
    files.forEach(f -> shown(() -> opened(f)));
    done.complete(null);
  }
  private static Info info(String text){ return Info.parse(text).orElseThrow(() -> new Reconciliator.Failed("The answer of the Fearless manager can not be read:\n"+text)); }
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
    return JOptionPane.showConfirmDialog(Top.frame, question, "Fearless", JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION;
  }
  private static Image image(Path file){
    try (var in= Files.newInputStream(file)){ return ImageIO.read(in).getScaledInstance(32, 32, Image.SCALE_SMOOTH); }
    catch (IOException e){ throw new UncheckedIOException(e); }
  }
  private static JButton button(Opener o, ArrayList<Opener> picked){
    var res= new JButton(o.message(), new ImageIcon(image(o.icon())));
    res.setHorizontalAlignment(SwingConstants.LEFT);
    res.addActionListener(_ -> picked(o, picked, res));
    return res;
  }
  private static void picked(Opener o, ArrayList<Opener> picked, JButton button){
    picked.add(o);
    SwingUtilities.getWindowAncestor(button).dispose();
  }
  private static Optional<Opener> askPick(List<Opener> openers){
    var picked= new ArrayList<Opener>();
    var panel= new JPanel(new GridLayout(0, 1, 0, 4));
    openers.forEach(o -> panel.add(button(o, picked)));
    JOptionPane.showOptionDialog(Top.frame, panel, "Fearless", JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, new Object[]{}, null);
    return picked.isEmpty() ? Optional.empty() : Optional.of(picked.getFirst());
  }
}
