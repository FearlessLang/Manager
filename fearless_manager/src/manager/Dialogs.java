package manager;

import java.awt.GridLayout;
import java.awt.Image;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import javax.imageio.ImageIO;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;

import manager.World.Opener;
import tools.Fs;

/// The dialogs that fearlessManager shows to the person.
final class Dialogs{
  /// fearlessManager has no window: this one keeps a dialog in front, and in the list of the open windows.
  private static void over(Consumer<JFrame> dialog){
    var top= new JFrame("Fearless");
    top.setUndecorated(true);
    top.setAlwaysOnTop(true);
    top.setLocationRelativeTo(null);
    top.setVisible(true);
    try{ dialog.accept(top); }
    finally{ top.dispose(); }
  }
  static void show(String text){ SwingUtilities.invokeLater(() -> over(top -> JOptionPane.showMessageDialog(top, text, "Fearless", JOptionPane.PLAIN_MESSAGE))); }
  static String question(List<String> extensions){
    return "A registered fearless project asks to open the files with these extensions:\n    "+extensions.stream().map(e -> "."+e).collect(Collectors.joining("   "))+"\nLet Fearless open those files from now on?";
  }
  static boolean ask(List<String> extensions){
    var yes= new AtomicBoolean();
    try{ SwingUtilities.invokeAndWait(() -> over(top -> yes.set(JOptionPane.showConfirmDialog(top, question(extensions), "Fearless", JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION))); }
    catch (InterruptedException | InvocationTargetException e){ throw new Error(e); }
    return yes.get();
  }
  static void pick(List<Opener> openers, Consumer<Optional<Opener>> picked){ SwingUtilities.invokeLater(() -> over(top -> picked.accept(pick(openers, top)))); }
  private static Optional<Opener> pick(List<Opener> openers, JFrame top){
    var res= new AtomicReference<Opener>();
    var panel= new JPanel(new GridLayout(0, 1, 0, 4));
    openers.forEach(o -> panel.add(button(o, res)));
    JOptionPane.showOptionDialog(top, panel, "Fearless", JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, new Object[]{}, null);
    return Optional.ofNullable(res.get());
  }
  private static JButton button(Opener o, AtomicReference<Opener> picked){
    var res= new JButton(row(o), new ImageIcon(image(o.icon())));
    res.setHorizontalAlignment(SwingConstants.LEFT);
    res.addActionListener(_ -> { picked.set(o); SwingUtilities.getWindowAncestor(res).dispose(); });
    return res;
  }
  static String row(Opener o){ return o.message().words().getFirst()+" of the project "+o.message().target().name(); }
  private static Image image(Path file){ return Fs.of(() -> ImageIO.read(file.toFile())).getScaledInstance(32, 32, Image.SCALE_SMOOTH); }
}
