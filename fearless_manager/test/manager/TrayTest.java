package manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Dialog;
import java.awt.GraphicsEnvironment;
import java.awt.Point;
import java.awt.SystemTray;
import java.awt.Window;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import javax.imageio.ImageIO;
import javax.swing.MenuSelectionManager;
import javax.swing.SwingUtilities;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import tools.ChildJvm;
import tools.Fs;
import tools.JavacTool;
import utils.OneOr;

final class TrayTest{
  @TempDir Path root;
  private static void macOsAsksToQuit() throws Exception{
    var script= "ObjC.import('AppKit'); $.NSRunningApplication.runningApplicationWithProcessIdentifier("+ProcessHandle.current().pid()+").terminate";
    assertEquals(0, Fs.processBuilder(List.of("osascript", "-l", "JavaScript", "-e", script)).inheritIO().start().waitFor());
  }
  @Test void onMacOsTheIconInTheMenuBarOpensTheTwoItems() throws Exception{
    if (!Fs.isMac()){ return; }
    var picked= new ArrayList<String>();
    Tray.show(new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB), () -> picked.add("open"), _ -> picked.add("quit"));
    SwingUtilities.invokeAndWait(() -> {
      var icon= OneOr.of("one icon", Stream.of(SystemTray.getSystemTray().getTrayIcons()));
      var menu= icon.getPopupMenu();
      assertEquals(List.of(Tray.open, Tray.quit), IntStream.range(0, menu.getItemCount()).mapToObj(i -> menu.getItem(i).getLabel()).toList());
      for (var i= 0; i < 2; i += 1){ Stream.of(menu.getItem(i).getActionListeners()).forEach(l -> l.actionPerformed(null)); }
      SystemTray.getSystemTray().remove(icon);
    });
    assertEquals(List.of("open", "quit"), picked);
  }
  @Test void onMacOsAQuitAsksThePersonAgainAfterANo() throws Exception{
    if (!Fs.isMac()){ return; }
    var asked= new LinkedBlockingQueue<Runnable>();
    Tray.show(new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB), () -> {}, asked::add);
    for (var i= 0; i < 3; i += 1){
      macOsAsksToQuit();
      Objects.requireNonNull(asked.poll(20, TimeUnit.SECONDS)).run();
    }
    SwingUtilities.invokeAndWait(() -> Stream.of(SystemTray.getSystemTray().getTrayIcons()).forEach(SystemTray.getSystemTray()::remove));
  }
  private static int closeDialogs(){
    var open= Stream.of(Window.getWindows()).filter(w -> w instanceof Dialog && w.isShowing()).toList();
    open.forEach(Window::dispose);
    return open.size();
  }
  @Test void aQuitPickedWhileTheQuestionIsOpenAddsNoSecondQuestion() throws Exception{
    if (GraphicsEnvironment.isHeadless()){ return; }
    var icons= Files.createDirectories(root.resolve("stdLib").resolve("base").resolve("icons"));
    ImageIO.write(new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB), "png", icons.resolve("fearless.png").toFile());
    var saved= System.getProperty(JavacTool.appDirKey);
    System.setProperty(JavacTool.appDirKey, root.toString());
    try{
      var answers= new LinkedBlockingQueue<String>();
      for (var _ : List.of("the first question", "the question after a no")){
        for (var i= 0; i < 2; i += 1){ Dialogs.quit(() -> answers.add("yes"), () -> answers.add("no")); }
        SwingUtilities.invokeAndWait(() -> {});
        SwingUtilities.invokeAndWait(() -> assertEquals(1, closeDialogs()));
        assertEquals("no", answers.poll(20, TimeUnit.SECONDS));
      }
      SwingUtilities.invokeAndWait(() -> {});
      assertEquals(List.of(), List.copyOf(answers));
    }
    finally{ DeployedTest.restore(JavacTool.appDirKey, saved); }
  }
  @Test void theImageInTheTrayIsScaledSmoothly() throws Exception{
    if (GraphicsEnvironment.isHeadless() || Fs.isMac() || !SystemTray.isSupported()){ return; }
    var stripes= new BufferedImage(480, 480, BufferedImage.TYPE_INT_ARGB);
    for (var y= 0; y < 480; y += 1){ for (var x= 0; x < 480; x += 1){ stripes.setRGB(x, y, x % 2 == 0 ? 0xff000000 : 0xffffffff); } }
    var tray= new Tray(stripes, () -> {}, () -> {});
    tray.watched(false);
    SwingUtilities.invokeAndWait(() -> {});
    var image= SystemTray.getSystemTray().getTrayIcons()[0].getImage();
    tray.watched(true);
    SwingUtilities.invokeAndWait(() -> {});
    var side= (int)Math.round(SystemTray.getSystemTray().getTrayIconSize().width*tray.corner.getGraphicsConfiguration().getDefaultTransform().getScaleX());
    var drawn= new BufferedImage(side, side, BufferedImage.TYPE_INT_ARGB);
    drawn.createGraphics().drawImage(image, 0, 0, side, side, null);
    var notGray= IntStream.range(0, side*side).map(i -> drawn.getRGB(i % side, i / side) & 255).filter(b -> b < 125 || b > 130).count();
    assertEquals(0, notGray);
  }
  @Test void theMenuOfTheIconInTheCornerTouchesThatIcon() throws Exception{
    if (GraphicsEnvironment.isHeadless()){ return; }
    var tray= new Tray(new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB), () -> {}, () -> {});
    tray.watched(true);
    SwingUtilities.invokeAndWait(() -> {});
    var bottom= new AtomicInteger();
    SwingUtilities.invokeAndWait(() -> {
      var click= new MouseEvent(tray.corner, MouseEvent.MOUSE_RELEASED, 0, 0, 5, 5, 1, false, MouseEvent.BUTTON1);
      Stream.of(tray.corner.getMouseListeners()).forEach(l -> l.mouseReleased(click));
      SwingUtilities.invokeLater(() -> {
        var menu= MenuSelectionManager.defaultManager().getSelectedPath()[0].getComponent();
        bottom.set(menu.getLocationOnScreen().y+menu.getHeight());
        menu.setVisible(false);
      });
    });
    SwingUtilities.invokeAndWait(() -> {});
    assertEquals(tray.corner.getY(), bottom.get(), 1.0);
  }
  static final class ManagerStart{
    @SuppressWarnings("restricted") public static void main(String[] args) throws Throwable{
      try{ Main.main(args); }
      catch (Error e){ System.out.print(e.getMessage()+", then "); }
      var linker= Linker.nativeLinker();
      var getenv= linker.downcallHandle(linker.defaultLookup().findOrThrow("getenv"), FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
      try (var arena= Arena.ofConfined()){
        var value= (MemorySegment)getenv.invokeExact(arena.allocateFrom("_JAVA_AWT_WM_NONREPARENTING"));
        System.out.print(value.equals(MemorySegment.NULL) ? "not set" : value.reinterpret(2).getString(0));
      }
    }
  }
  @Test void onSwayAndHyprlandFearlessManagerTellsJavaThatTheWindowManagerDoesNotReparent() throws Exception{
    if (Fs.isWindows()){ return; }
    for (var variable : List.of("SWAYSOCK", "HYPRLAND_INSTANCE_SIGNATURE")){
      var out= new StringBuffer();
      ChildJvm.start(List.of("--enable-native-access=ALL-UNNAMED", "-cp", System.getProperty("java.class.path"), ManagerStart.class.getName()), Map.of(variable, "x"), out::append).await();
      assertEquals("Broken Environment, then 1", out.toString());
    }
  }
  static final class LateTray{
    static final String source= """
      package java.awt;
      public class SystemTray{
        public static boolean isSupported(){ return Boolean.getBoolean("late_tray"); }
        public static SystemTray getSystemTray(){
          if (!isSupported()){ throw new UnsupportedOperationException(); }
          return new SystemTray();
        }
        public void add(TrayIcon icon){
          System.out.print("the icon is in the tray");
          System.out.flush();
          Runtime.getRuntime().halt(0);
        }
        public void remove(TrayIcon icon){}
        public TrayIcon[] getTrayIcons(){ return new TrayIcon[0]; }
        public Dimension getTrayIconSize(){ return new Dimension(24, 24); }
        public void addPropertyChangeListener(String name, java.beans.PropertyChangeListener listener){}
      }
      """;
    public static void main(String[] args) throws Exception{
      var tray= new Tray(new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB), () -> {}, () -> {});
      tray.watched(false);
      SwingUtilities.invokeAndWait(() -> {});
      SwingUtilities.invokeAndWait(() -> System.out.print(tray.corner.isVisible() ? "the icon is in the corner, then " : "the icon is nowhere, then "));
      System.setProperty("late_tray", "true");
      Thread.sleep(20_000);
      System.out.print("the icon is still in the corner");
      System.exit(0);
    }
  }
  static final class Ends{
    public static void main(String[] args) throws Exception{
      var tray= new Tray(new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB), () -> {}, () -> {});
      tray.watched(false);
      tray.menuAt(new Point(100, 100));
      SwingUtilities.invokeAndWait(() -> {});
      Tray.end();
    }
  }
  @Test void theJvmEndsWhenTheTrayEnds() throws Exception{
    if (GraphicsEnvironment.isHeadless()){ return; }
    var jvm= ChildJvm.start(List.of("-cp", System.getProperty("java.class.path"), Ends.class.getName()), System.out::print);
    try{ assertTrue(jvm.p().waitFor(60, TimeUnit.SECONDS)); }
    finally{ jvm.kill(); }
    assertEquals(0, jvm.await());
  }
  @Test void theIconMovesIntoATrayThatComesLater() throws Exception{
    if (GraphicsEnvironment.isHeadless()){ return; }
    var source= root.resolve("source").resolve("java").resolve("awt").resolve("SystemTray.java");
    Files.createDirectories(source.getParent());
    Files.writeString(source, LateTray.source);
    var classes= root.resolve("classes");
    Fs.runTool("javac", List.of("--patch-module", "java.desktop="+root.resolve("source"), "-d", classes.toString(), source.toString()));
    var out= new StringBuffer();
    ChildJvm.start(List.of("-Xshare:off", "--patch-module", "java.desktop="+classes, "-cp", System.getProperty("java.class.path"), LateTray.class.getName()), out::append).await();
    assertEquals("the icon is in the corner, then the icon is in the tray", out.toString());
  }
}
