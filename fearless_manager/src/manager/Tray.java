package manager;

import java.awt.AWTException;
import java.awt.Color;
import java.awt.Desktop;
import java.awt.Dialog;
import java.awt.Dialog.ModalExclusionType;
import java.awt.GraphicsDevice;
import java.awt.GraphicsDevice.WindowTranslucency;
import java.awt.GraphicsEnvironment;
import java.awt.Image;
import java.awt.MenuItem;
import java.awt.MouseInfo;
import java.awt.Point;
import java.awt.PopupMenu;
import java.awt.SystemTray;
import java.awt.Toolkit;
import java.awt.TrayIcon;
import java.awt.Window;
import java.awt.desktop.AppReopenedListener;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BaseMultiResolutionImage;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;

import javax.swing.ImageIcon;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPopupMenu;
import javax.swing.JWindow;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;

import tools.Fs;
import utils.OneOr;

class Tray{
  static final String open= "Open Fearless";
  static final String quit= "Quit Fearless";
  private static final int side= 48;
  private static Runnable quitAnswer= () -> {};
  final Runnable onOpen;
  final Runnable onQuit;
  private final Image image;
  private final JPopupMenu menu= new JPopupMenu();
  private final Window anchor= anchor();
  private final Timer away= new Timer(3000, _ -> menu.setVisible(false));
  private final Timer updates= new Timer(2000, _ -> update());
  @SuppressWarnings("serial") final JWindow corner= new JWindow(){
    @Override public void dispose(){
      updates.stop();
      if (icon != null){ SystemTray.getSystemTray().remove(icon); }
      super.dispose();
    }
  };
  private TrayIcon icon;
  private boolean watched= false;
  static void show(Image image, Runnable onOpen, Consumer<Runnable> onQuit){
    if (!Fs.isMac()){ SwingUtilities.invokeLater(() -> Sni.start(new Tray(image, onOpen, () -> onQuit.accept(() -> {})))); return; }
    SwingUtilities.invokeLater(() -> inMenuBar(image, onOpen, () -> onQuit.accept(() -> {})));
    Desktop.getDesktop().addAppEventListener((AppReopenedListener)_ -> onOpen.run());
    Desktop.getDesktop().setQuitHandler((_, r) -> { quitAnswer = r::performQuit; onQuit.accept(r::cancelQuit); });
  }
  private static void inMenuBar(Image image, Runnable onOpen, Runnable onQuit){
    var tray= SystemTray.getSystemTray();
    var side= tray.getTrayIconSize().width;
    var menu= new PopupMenu();
    menu.add(item(open, onOpen));
    menu.add(item(quit, onQuit));
    try{ tray.add(new TrayIcon(new BaseMultiResolutionImage(scaled(image, side).getImage(), scaled(image, 2*side).getImage()), "Fearless", menu)); }
    catch (AWTException e){ throw new Error(e); }
  }
  private static MenuItem item(String text, Runnable action){
    var res= new MenuItem(text);
    res.addActionListener(_ -> action.run());
    return res;
  }
  static void end(){
    SwingUtilities.invokeLater(() -> {
      quitAnswer.run();
      if (Fs.isMac()){ Stream.of(SystemTray.getSystemTray().getTrayIcons()).forEach(SystemTray.getSystemTray()::remove); }
      Stream.of(Window.getWindows()).forEach(Window::dispose);
    });
  }
  Tray(Image image, Runnable onOpen, Runnable onQuit){
    this.image= image;
    this.onOpen= onOpen;
    this.onQuit= onQuit;
    menu.add(open).addActionListener(_ -> onOpen.run());
    menu.add(quit).addActionListener(_ -> onQuit.run());
    away.setRepeats(false);
    Stream.concat(Stream.of(menu), Stream.of(menu.getComponents())).forEach(c -> c.addMouseListener(new MouseAdapter(){
      @Override public void mouseEntered(MouseEvent e){ away.stop(); }
      @Override public void mouseExited(MouseEvent e){ away.restart(); }
    }));
    menu.addPopupMenuListener(new PopupMenuListener(){
      @Override public void popupMenuWillBecomeVisible(PopupMenuEvent e){}
      @Override public void popupMenuWillBecomeInvisible(PopupMenuEvent e){ anchor.setVisible(false); }
      @Override public void popupMenuCanceled(PopupMenuEvent e){}
    });
    corner.add(new JLabel(scaled(side)));
    corner.addMouseListener(click(corner::getLocation));
    if (corner.getGraphicsConfiguration().getDevice().isWindowTranslucencySupported(WindowTranslucency.PERPIXEL_TRANSLUCENT)){ corner.setBackground(new Color(0, true)); }
    corner.setType(Window.Type.POPUP);
    anchor.setType(Fs.isLinux() ? Window.Type.POPUP : Window.Type.UTILITY);
    anchor.addWindowFocusListener(new WindowAdapter(){
      @Override public void windowLostFocus(WindowEvent e){ menu.setVisible(false); }
    });
    for (Window w : List.of(corner, anchor)){
      w.setAlwaysOnTop(true);
      w.setModalExclusionType(ModalExclusionType.APPLICATION_EXCLUDE);
    }
    updates.start();
  }
  private static Window anchor(){
    if (Fs.isLinux()){ return new JWindow(); }
    var res= new JDialog((Dialog)null);
    res.setUndecorated(true);
    return res;
  }
  ImageIcon scaled(int side){ return scaled(image, side); }
  private static ImageIcon scaled(Image image, int side){ return new ImageIcon(image.getScaledInstance(side, side, Image.SCALE_SMOOTH)); }
  private MouseAdapter click(Supplier<Point> at){
    return new MouseAdapter(){
      @Override public void mouseReleased(MouseEvent e){ menuAt(at.get()); }
    };
  }
  void watched(boolean present){ SwingUtilities.invokeLater(() -> { watched = present; update(); }); }
  void menuAt(Point at){ SwingUtilities.invokeLater(() -> menu(at)); }
  private void update(){
    var s= GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
    corner.setBounds(s.x+s.width-side, s.y+s.height-side, side, side);
    if (watched && SystemTray.isSupported()){ SystemTray.getSystemTray().remove(icon); }
    var alone= !watched && !(SystemTray.isSupported() && putInTray(SystemTray.getSystemTray()));
    if (corner.isVisible() != alone){ corner.setVisible(alone); }
  }
  private boolean putInTray(SystemTray tray){
    if (icon == null){
      icon = new TrayIcon(scaled((int)Math.round(tray.getTrayIconSize().width*corner.getGraphicsConfiguration().getDefaultTransform().getScaleX())).getImage());
      icon.setImageAutoSize(!Fs.isLinux());
      icon.addMouseListener(click(() -> MouseInfo.getPointerInfo().getLocation()));
    }
    try{ if (!List.of(tray.getTrayIcons()).contains(icon)){ tray.add(icon); } }
    catch (AWTException _){ return false; }
    if (Fs.isLinux()){ fit(); }
    return true;
  }
  private void fit(){
    var frame= OneOr.of("one window of the tray icon", Stream.of(Window.getWindows()).filter(w -> w.isDisplayable() && w.getClass().getName().equals("sun.awt.X11.XTrayIconPeer$XTrayIconEmbeddedFrame")));
    var size= Math.min(frame.getWidth(), frame.getHeight());
    if (size != icon.getImage().getWidth(null)){ icon.setImage(scaled(size).getImage()); }
  }
  private void menu(Point at){
    var env= GraphicsEnvironment.getLocalGraphicsEnvironment();
    var screen= Stream.of(env.getScreenDevices()).map(GraphicsDevice::getDefaultConfiguration).filter(c -> c.getBounds().contains(at)).findFirst().orElse(env.getDefaultScreenDevice().getDefaultConfiguration());
    var b= screen.getBounds();
    var in= Toolkit.getDefaultToolkit().getScreenInsets(screen);
    var size= menu.getPreferredSize();
    var x= Math.clamp(at.x, b.x+in.left, b.x+b.width-in.right-size.width);
    var free= Math.clamp(at.y, b.y+in.top, b.y+b.height-in.bottom-size.height);
    var covers= free <= at.y && at.y < free+size.height;
    var y= covers ? Math.max(b.y+in.top, at.y-size.height) : free;
    away.restart();
    anchor.setBounds(x, y, 1, 1);
    anchor.setVisible(true);
    menu.setInvoker(anchor);
    menu.setLocation(x, y);
    menu.setVisible(true);
  }
}
