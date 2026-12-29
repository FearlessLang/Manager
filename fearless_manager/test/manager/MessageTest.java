package manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import manager.Message.Base16;
import manager.Message.Target;

class MessageTest{
  static String onDesk(String text){
    var here= java.nio.file.Path.of("").toAbsolutePath();
    return text.replace("Base16:2F78", Desk.base16(here.resolve("x")).typed()).replace("Base16:2F79", Desk.base16(here.resolve("y")).typed());
  }
  static String typed(Target t){ return t instanceof Target.Full f ? f.typed() : "Name("+t.name()+")"; }
  static String typed(Message m){
    var targets= m.targets();
    var words= m.words();
    var head= switch (m.verb()){ case EditMetadataFile -> "EditMetadata"; case ForgetPath -> "Forget"; case TerminatePath -> "Terminate"; default -> m.verb().name(); };
    var tail= switch (m.verb()){
      case EditMetadata -> Stream.of(m.info().str());
      case Mount -> Stream.of(typed(targets.get(0)), words.get(0), typed(targets.get(1)));
      case Attenuate -> Stream.of(typed(m.target()), words.get(0), String.join(" ", words.subList(1, words.size())));
      case Run -> Stream.of(typed(m.target()), words.get(0), m.path().map(Base16::typed).orElse("NoFile"));
      default -> Stream.of(targets.stream().map(MessageTest::typed), m.path().stream().map(Base16::typed), words.stream()).flatMap(s -> s);
    };
    return Stream.concat(Stream.of(head), tail).collect(Collectors.joining(" "));
  }
  static void ok(String text){ assertEquals(onDesk(text), typed(Message.parse(onDesk(text)).orElseThrow())); }
  @Test void aBase16ThatEncodesNoAbsolutePathOfTheDeskIsNotInAMessage(){
    var relative= tools.Fs.isWindows() ? "Base16:7800" : "Base16:78";
    var noPath= tools.Fs.isWindows() ? "Base16:41" : "Base16:00";
    List.of("Register "+relative, "Terminate "+relative, "Forget Full(hello "+relative+")", "Register "+noPath, "Run Name(hello) hello.Main "+noPath).forEach(MessageTest::no);
  }
  static void no(String text){ assertTrue(Message.parse(text).isEmpty(), text); }
  static String base16(String path){ return "Base16:"+java.util.HexFormat.of().withUpperCase().formatHex(path.getBytes(tools.Fs.isWindows() ? java.nio.charset.StandardCharsets.UTF_16LE : java.nio.charset.StandardCharsets.UTF_8)); }
  @Test void aPathInAnotherFormIsNotInAMessage(){
    var here= java.nio.file.Path.of("").toAbsolutePath().toString();
    var s= java.io.File.separator;
    ok("Register "+base16(here+s+"x"));
    Stream.of(s+s+"x", s+"x"+s, s+"."+s+"x", s+"x"+s+".", s+"y"+s+".."+s+"x", s+"x"+s+"..").map(p -> base16(here+p)).forEach(p -> {
      no("Register "+p);
      no("Forget Full(hello "+p+")");
      no("Run Name(hello) hello.Main "+p);
    });
    if (tools.Fs.isWindows()){ no("Register "+base16(here+"/x")); }
  }
  @Test void everyFormIsAMessage(){
    List.of(
      "EditMetadata Base16:2F78", "EditMetadata [{\"kind\":\"idle\",\"path\":\"Str:\\\"C:\\\\\\\\data\\\"\"}]", "EditMetadata null",
      "Metadata", "Names", "Register Base16:2F78", "Forget Name(hello)", "Forget Full(hello Base16:2F78)", "Forget Base16:2F78",
      "Kind Name(hello) idle", "Kind Name(hello) code", "Kind Name(hello) data",
      "Mount Name(hello) hello.Diary Full(notes Base16:2F79)", "Unmount Name(hello) hello._Diary'",
      "Attenuate Name(hello) hello.Main base.NoManager hello.NoGui", "Attenuate Name(hello) hello.Main ",
      "Run Name(hello) hello.Main NoFile", "Run Name(hello) hello.Main Base16:2F78",
      "Open Base16:2F78", "Compile Name(_h1)", "Packages Name(hello)", "PackageInfo Name(hello) base",
      "DeleteCache Name(hello)", "Terminate Name(hello)", "Terminate Base16:2F78", "Follow Name(hello)", "Changes", "RefreshCache", "Quit"
      ).forEach(MessageTest::ok);
  }
  @Test void notAMessage(){
    List.of(
      "", "Quit ", " Quit", "quit", "Names\n", "Forget Name(Hello)", "Forget Name(con)", "Forget Name(hello) ", "Forget Base16:2f78", "Forget Base16:2F7", "Forget Base16:",
      "Kind Name(hello) dataRead", "Unmount Name(hello) Diary", "Unmount Name(hello) aux.Diary", "Attenuate Name(hello) hello.Main", "Attenuate Name(hello) hello.Main  base.NoManager",
      "Run Name(hello) hello.Main", "Run Name(hello) hello.Main nofile", "PackageInfo Name(hello) Base", "EditMetadata {\"a\":1}", "EditMetadata {\"a\":\"b\",\"a\":\"c\"}", "EditMetadata"
      ).forEach(MessageTest::no);
  }
  @Test void anInfoThatIsNotWrittenAsSerializedIsNotInAMessage(){
    List.of("EditMetadata  null", "EditMetadata null ", "EditMetadata []", "EditMetadata {}", "EditMetadata \"\"", "EditMetadata [ null]", "EditMetadata {\"b\":null,\"a\":null}").forEach(MessageTest::no);
  }
  @Test void infoText(){
    var text= "{\"k\":[\"a\\nb\",null,{\"q\":\"\\\"\\\\\"}],\"z\":null}";
    assertEquals(text, Info.parse(" { \"z\" : null,\n\"k\":[ \"a\\nb\" , null,{\"q\":\"\\\"\\\\\"}] } ").orElseThrow().str());
    assertEquals(Info.empty, Info.parse("[]").orElseThrow());
    assertEquals(Info.empty, Info.parse("{}").orElseThrow());
    assertEquals(Info.empty, Info.parse("\"\"").orElseThrow());
  }
}
