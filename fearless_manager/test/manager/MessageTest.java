package manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class MessageTest{
  static void ok(String text){ assertEquals(text, Message.parse(text).orElseThrow().typed()); }
  static void no(String text){ assertTrue(Message.parse(text).isEmpty(), text); }
  @Test void everyFormIsAMessage(){
    List.of(
      "EditMetadata Base16:2F78", "EditMetadata [{\"kind\":\"idle\",\"path\":\"Str:\\\"C:\\\\\\\\data\\\"\"}]", "EditMetadata null",
      "Metadata", "Names", "Register Base16:2F78", "Forget Name(hello)", "Forget Full(hello Base16:2F78)", "Forget Base16:2F78",
      "Kind Name(hello) idle", "Kind Name(hello) code", "Kind Name(hello) data",
      "Mount Name(hello) hello.Diary Full(notes Base16:2F79)", "Unmount Name(hello) hello._Diary'",
      "Attenuate Name(hello) hello.Main base.NoManager hello.NoGui", "Attenuate Name(hello) hello.Main ",
      "Run Name(hello) hello.Main NoFile", "Run Name(hello) hello.Main Base16:2F78",
      "Openers Base16:2F78", "Extensions", "Compile Name(_h1)", "Packages Name(hello)", "PackageInfo Name(hello) base",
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
  @Test void infoText(){
    var text= "{\"k\":[\"a\\nb\",null,{\"q\":\"\\\"\\\\\"}],\"z\":null}";
    assertEquals(text, Info.parse(" { \"z\" : null,\n\"k\":[ \"a\\nb\" , null,{\"q\":\"\\\"\\\\\"}] } ").orElseThrow().str());
    assertEquals(Info.empty, Info.parse("[]").orElseThrow());
    assertEquals(Info.empty, Info.parse("{}").orElseThrow());
    assertEquals(Info.empty, Info.parse("\"\"").orElseThrow());
  }
}
