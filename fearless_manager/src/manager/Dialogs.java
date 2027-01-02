package manager;

import java.awt.Desktop;
import java.awt.Dialog;
import java.awt.GridLayout;
import java.awt.Image;
import java.io.ByteArrayInputStream;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import javax.imageio.ImageIO;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;

import manager.World.Opener;
import tools.Fs;
import utils.Streams;

final class Dialogs{
  private static Object shown(JOptionPane pane){
    var dialog= new JDialog((Dialog)null, "Fearless", true);
    pane.addPropertyChangeListener(JOptionPane.VALUE_PROPERTY, _ -> dialog.dispose());
    dialog.setIconImage(read(Deployed.baseIcon("IconsFearless")));
    dialog.setContentPane(pane);
    dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
    dialog.setAlwaysOnTop(true);
    dialog.setResizable(false);
    dialog.pack();
    dialog.setLocationRelativeTo(null);
    if (Fs.isMac()){ Desktop.getDesktop().requestForeground(true); }
    dialog.setVisible(true);
    return pane.getValue();
  }
  static void show(String text){ SwingUtilities.invokeLater(() -> shown(new JOptionPane(text, JOptionPane.PLAIN_MESSAGE))); }
  static String question(List<String> extensions){
    return "A registered fearless project asks to open the files with these extensions:\n    "+extensions.stream().map(e -> "."+e).collect(Collectors.joining("   "))+"\nLet Fearless open those files from now on?";
  }
  private static boolean yes(String question){ return Integer.valueOf(JOptionPane.YES_OPTION).equals(shown(new JOptionPane(question, JOptionPane.QUESTION_MESSAGE, JOptionPane.YES_NO_OPTION))); }
  private static boolean quitAsked= false;
  static void quit(Runnable yes, Runnable no){ SwingUtilities.invokeLater(() -> { if (!quitAsked){ askQuit(yes, no); } }); }
  private static void askQuit(Runnable yes, Runnable no){
    quitAsked = true;
    var answer= yes("Quit Fearless? Every running main ends.") ? yes : no;
    quitAsked = false;
    answer.run();
  }
  static boolean ask(List<String> extensions){
    var yes= new AtomicBoolean();
    try{ SwingUtilities.invokeAndWait(() -> yes.set(yes(question(extensions)))); }
    catch (InterruptedException | InvocationTargetException e){ throw new Error(e); }
    return yes.get();
  }
  static void pick(List<Opener> openers, Consumer<Optional<Opener>> picked){
    var icons= openers.stream().map(Dialogs::icon).toList();
    SwingUtilities.invokeLater(() -> picked.accept(pick(openers, icons)));
  }
  private static ImageIcon icon(Opener o){
    try{ return new ImageIcon(read(o.icon()).getScaledInstance(32, 32, Image.SCALE_SMOOTH)); }
    catch (RuntimeException _){ throw new Refused("The image of the icon of "+row(o)+" can not be read."); }
  }
  private static Optional<Opener> pick(List<Opener> openers, List<ImageIcon> icons){
    var panel= new JPanel(new GridLayout(0, 1, 0, 4));
    var pane= new JOptionPane(panel, JOptionPane.PLAIN_MESSAGE, JOptionPane.DEFAULT_OPTION, null, new Object[]{});
    Streams.zip(openers, icons).forEach((o, i) -> panel.add(button(o, i, pane)));
    return shown(pane) instanceof Opener o ? Optional.of(o) : Optional.empty();
  }
  private static JButton button(Opener o, ImageIcon icon, JOptionPane pane){
    var res= new JButton(row(o), icon);
    res.setHorizontalAlignment(SwingConstants.LEFT);
    res.addActionListener(_ -> pane.setValue(o));
    return res;
  }
  static String row(Opener o){ return o.message().words().getFirst()+" of the project "+o.message().target().name(); }
  static Image read(Path file){
    if (!file.toString().endsWith(".svg")){ return Fs.of(() -> ImageIO.read(file.toFile())); }
    return Fs.of(() -> ImageIO.read(new ByteArrayInputStream(Reconciliator.svg(file).orElseThrow().png().apply(512))));
  }
}
