package manager;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.awt.Dialog;
import java.awt.GraphicsEnvironment;
import java.awt.SystemTray;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import tools.Fs;
import tools.JavacTool;

final class TrayTest{
  @TempDir Path root;
  private static void macOsAsksToQuit() throws Exception{
    var script= "ObjC.import('AppKit'); $.NSRunningApplication.runningApplicationWithProcessIdentifier("+ProcessHandle.current().pid()+").terminate";
    assertEquals(0, Fs.processBuilder(List.of("osascript", "-l", "JavaScript", "-e", script)).inheritIO().start().waitFor());
  }
  @Test void onMacOsAQuitAsksThePersonAgainAfterANo() throws Exception{
    if (!Fs.isMac()){ return; }
    var asked= new LinkedBlockingQueue<Runnable>();
    Tray.show(new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB), () -> {}, asked::add);
    for (var i= 0; i < 3; i += 1){
      macOsAsksToQuit();
      Objects.requireNonNull(asked.poll(20, TimeUnit.SECONDS)).run();
    }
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
    var keys= List.of(JavacTool.appDirKey, JavacTool.launcherKey);
    var saved= keys.stream().map(System::getProperty).toList();
    System.setProperty(JavacTool.appDirKey, root.toString());
    System.setProperty(JavacTool.launcherKey, JavacTool.consoleKey);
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
    finally{ for (var i= 0; i < keys.size(); i += 1){ DeployedTest.restore(keys.get(i), saved.get(i)); } }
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
}
