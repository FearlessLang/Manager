package fileAssociationsTests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import fileAssociations.FileAssociations;
import tools.Fs;

/// Two processes on fearlessAssociations.lock: main is the first process, and holds the lock from the file held to the file release.
final class LockTest{
  @TempDir Path tmp;
  private final Path lockFolder= FileAssociations.lockFolder;
  @AfterEach void restore(){ FileAssociations.lockFolder = lockFolder; }
  static void main(String[] args){
    var folder= Path.of(args[0]);
    FileAssociations.lockFolder = folder;
    FileAssociations.locked(() -> heldUntilReleased(folder));
  }
  private static void heldUntilReleased(Path folder){
    Fs.ofV(() -> Files.createFile(folder.resolve("held")));
    until(() -> Files.exists(folder.resolve("release")));
  }
  private static void until(BooleanSupplier ok){
    try{ for (var i= 0; !ok.getAsBoolean(); i += 1){ assertTrue(i < 1500); Thread.sleep(20); } }
    catch (InterruptedException e){ throw new AssertionError(e); }
  }
  @Test void theLockOfOneProcessExcludesAnotherProcessUntilTheEnd() throws Exception{
    FileAssociations.lockFolder = tmp;
    var file= tmp.resolve("fearlessAssociations.lock");
    var java= Path.of(System.getProperty("java.home"), "bin", "java").toString();
    var first= new ProcessBuilder(java, "-ea", "-cp", System.getProperty("java.class.path"), LockTest.class.getName(), tmp.toString()).inheritIO().start();
    until(() -> Files.exists(tmp.resolve("held")));
    try (var ch= FileChannel.open(file, StandardOpenOption.WRITE)){ assertNull(ch.tryLock(Long.MAX_VALUE - 1, 1, false)); }
    var ran= new ArrayList<String>();
    Files.createFile(tmp.resolve("release"));
    FileAssociations.locked(() -> ran.add("second"));
    assertEquals(0, first.waitFor());
    assertEquals(List.of("second"), ran);
    assertFalse(Files.exists(file));
  }
}
