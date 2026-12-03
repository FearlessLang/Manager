package onClickTests;

import static java.nio.charset.StandardCharsets.UTF_16LE;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opentest4j.AssertionFailedError;

import fileAssociations.Reconciliator;
import onClick.Main;
import onClick.Main.Opener;
import tools.Fs;
import utils.Err;

/// The Stories of fearlessOnClick, with a program standing for fearlessMessage: that program adds its one argument to the file log.txt, and prints the answer of the test.
final class StoriesTest{
  static{ Err.setUp(AssertionFailedError.class, Assertions::assertEquals, Assertions::assertTrue); }
  @TempDir Path tmp;
  private final Function<String,Path> sibling= Main.sibling;
  private final Consumer<String> show= Main.show;
  private final Function<List<Opener>,Optional<Opener>> pick= Main.pick;
  private final List<String> shown= new ArrayList<>();
  private final List<List<Opener>> offered= new ArrayList<>();
  @BeforeEach void desk(){
    Main.show = shown::add;
    Main.pick = os -> { offered.add(os); return Optional.of(os.getLast()); };
  }
  @AfterEach void restore(){
    Main.sibling = sibling;
    Main.show = show;
    Main.pick = pick;
  }
  /// answers: the body of a Java method that prints the answer of the message in the variable message.
  private void fearlessMessage(String answers){
    var program= tmp.resolve("Message.java");
    Fs.writeUtf8(program, """
import java.nio.file.*;
void main(String[] args) throws Exception{
  Files.writeString(Path.of(args[0]), args[1]+"\\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
  var message= args[1];
  var out= new java.io.PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), true, "UTF-8");
"""+answers+"""
}
""");
    var java= Path.of(System.getProperty("java.home"), "bin", "java");
    var launcher= tmp.resolve(Fs.isWindows() ? "message.cmd" : "message");
    Fs.writeUtf8(launcher, Fs.isWindows() ? "@\""+java+"\" \""+program+"\" \""+tmp.resolve("log.txt")+"\" %*\n" : "#!/bin/sh\nexec '"+java+"' '"+program+"' '"+tmp.resolve("log.txt")+"' \"$@\"\n");
    assertTrue(launcher.toFile().setExecutable(true));
    Main.sibling = _ -> launcher;
  }
  private String log(){ return Fs.readUtf8(tmp.resolve("log.txt")).replace("\r\n", "\n"); }
  private static String base16(Path p){ return "Base16:"+HexFormat.of().withUpperCase().formatHex(p.toString().getBytes(Fs.isWindows() ? UTF_16LE : UTF_8)); }
  private Path png(){
    var file= tmp.resolve("icon.png");
    Fs.ofV(() -> ImageIO.write(new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB), "png", file.toFile()));
    return file;
  }
  private String openers(String... messages){
    var es= List.of(messages).stream().map(m -> "{\\\"icon\\\":\\\""+base16(png())+"\\\",\\\"message\\\":\\\""+m+"\\\"}").toList();
    return "  out.print(\"\\0Applied\\n\\0"+(es.isEmpty() ? "null" : "["+String.join(",", es)+"]")+"\");\n";
  }
  @Test void aProjectFileRegistersTheFolderThatHoldsIt(){
    fearlessMessage("  out.print(\"\\0Applied\\n\\0\");\n");
    Main.opened(tmp.resolve("hello").resolve("hello.fearless"));
    assertEquals("Register "+base16(tmp.resolve("hello"))+"\n", log());
    assertEquals(List.of(), shown);
  }
  @Test void aFileWithOneOpenerSendsTheMessageOfThatOpener(){
    fearlessMessage("  if (message.startsWith(\"Openers \")){\n  "+openers("Run Name(hello) hello.A NoFile")+"  return; }\n  out.print(\"\\0Applied\\n\\0\");\n");
    Main.opened(tmp.resolve("notes.txt"));
    assertEquals("Openers "+base16(tmp.resolve("notes.txt"))+"\nRun Name(hello) hello.A NoFile\n", log());
    assertEquals(List.of(), offered);
  }
  @Test void aFileWithManyOpenersSendsTheMessageThatThePersonPicks(){
    fearlessMessage("  if (message.startsWith(\"Openers \")){\n  "+openers("Run Name(hello) hello.A NoFile", "Run Name(hello) hello.B NoFile")+"  return; }\n  out.print(\"\\0Applied\\n\\0\");\n");
    Main.opened(tmp.resolve("notes.txt"));
    assertEquals(List.of(List.of(new Opener(png(), "Run Name(hello) hello.A NoFile"), new Opener(png(), "Run Name(hello) hello.B NoFile"))), offered);
    assertEquals("Openers "+base16(tmp.resolve("notes.txt"))+"\nRun Name(hello) hello.B NoFile\n", log());
  }
  @Test void theRowOfAnOpenerInTheDialogNamesTheMainAndTheProject(){
    assertEquals("hello.A of the project hello", Main.row(new Opener(png(), "Run Full(hello Base16:4100) hello.A Base16:4200")));
  }
  @Test void aFileWithNoOpenerShowsThatNoMainOpensIt(){
    fearlessMessage(openers());
    Main.opened(tmp.resolve("notes.txt"));
    assertEquals(List.of("No main of a registered fearless project opens the file\n"+tmp.resolve("notes.txt")), shown);
    assertEquals("Openers "+base16(tmp.resolve("notes.txt"))+"\n", log());
  }
  @Test void aProjectFileThatIsNotAProjectNameIsOpenedAsAnyOtherFile(){
    fearlessMessage(openers());
    Main.opened(tmp.resolve("Hello.fearless"));
    assertEquals("Openers "+base16(tmp.resolve("Hello.fearless"))+"\n", log());
  }
  @Test void aRefusedMessageGivesTheErrorOfTheAnswer(){
    fearlessMessage("  out.print(\"\\0Refused\\n\\0The folder holds no \\0\\0 fearless project.\");\n");
    var failed= assertThrows(Reconciliator.Failed.class, () -> Main.opened(tmp.resolve("hello").resolve("hello.fearless")));
    assertEquals("The folder holds no \0 fearless project.", failed.getMessage());
  }
  @Test void aFearlessMessageThatPrintsNoAnswerGivesWhatItPrintsAsError(){
    fearlessMessage("  System.err.print(\"The Fearless manager is not reachable.\");\n");
    var failed= assertThrows(Reconciliator.Failed.class, () -> Main.opened(tmp.resolve("hello").resolve("hello.fearless")));
    Err.strCmp("The program fearlessMessage printed no answer.\nThe Fearless manager is not reachable.", failed.getMessage());
  }
}
