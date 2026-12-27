package manager;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import tools.Fs;

final class TrayTest{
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
}
