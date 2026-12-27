package manager;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.awt.Point;
import java.awt.SystemTray;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.Locale;

import javax.swing.SwingUtilities;

import org.junit.jupiter.api.Test;

import manager.Sni.Msg;
import manager.Sni.Reader;
import manager.Sni.Writer;
import tools.Fs;

final class SniTest{
  @Test void aCallIsFramedAndParsedBack(){
    var bytes= Sni.frame(7, 1, 0, "org.kde.StatusNotifierWatcher", "/StatusNotifierWatcher", "org.kde.StatusNotifierWatcher", "RegisterStatusNotifierItem", null, "s", new Writer().str("/StatusNotifierItem"));
    var m= Sni.parse(bytes);
    assertEquals(1, m.type());
    assertEquals(7, m.serial());
    assertEquals(0, m.replySerial());
    assertEquals("RegisterStatusNotifierItem", m.member());
    assertEquals("/StatusNotifierWatcher", m.fields()[1]);
    assertEquals("org.kde.StatusNotifierWatcher", m.fields()[6]);
    assertEquals("s", m.signature());
    assertNull(m.sender());
    assertEquals("/StatusNotifierItem", m.body().str());
    assertEquals(bytes.length, m.body().pos);
  }
  @Test void aReplyCarriesTheSerialItAnswers(){
    var m= Sni.parse(Sni.frame(3, 2, 7, ":1.5", null, null, null, null, "", new Writer()));
    assertEquals(2, m.type());
    assertEquals(7, m.replySerial());
    assertEquals(":1.5", m.fields()[6]);
    assertEquals("", m.signature());
    assertEquals(0, m.body().buf.length%8);
  }
  @Test void anErrorNamesItselfAndExplains(){
    var m= Sni.parse(Sni.frame(4, 3, 7, ":1.5", null, null, null, "org.freedesktop.DBus.Error.UnknownMethod", "s", new Writer().str("no such method")));
    assertEquals(3, m.type());
    assertEquals("org.freedesktop.DBus.Error.UnknownMethod", m.error());
    assertEquals("no such method", m.body().str());
  }
  @Test void getAllListsEveryPropertyWithItsSignature(){
    var icon= new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
    icon.setRGB(0, 0, 0x80FF0010);
    icon.setRGB(1, 1, 0xFF00FF00);
    var w= Sni.all(Sni.itemPath, icon);
    var r= new Reader(w.bytes(), 0, false);
    int len= r.u32();
    r.pad(8);
    assertEquals(w.pos-8, len);
    var seen= new LinkedHashMap<String,String>();
    while (r.pos < w.pos){
      r.pad(8);
      var key= r.str();
      var sig= r.sig();
      switch (sig){
        case "s","o" -> seen.put(key, r.str());
        case "b" -> seen.put(key, ""+r.u32());
        case "a(iiay)" -> seen.put(key, pixmaps(r));
        default -> throw new AssertionError(sig);
      }
    }
    assertEquals(w.pos, r.pos);
    assertEquals(String.join(",", Sni.props(Sni.itemPath)), String.join(",", seen.keySet()));
    assertEquals("ApplicationStatus", seen.get("Category"));
    assertEquals("fearless-manager", seen.get("Id"));
    assertEquals("", seen.get("Title"));
    assertEquals("Active", seen.get("Status"));
    assertEquals("/MenuBar", seen.get("Menu"));
    assertEquals("1", seen.get("ItemIsMenu"));
    assertEquals("[2x2:80ff0010 00000000 00000000 ff00ff00]", seen.get("IconPixmap"));
  }
  @Test void theMenuLayoutIsTheRootHoldingOpenAndQuit(){
    var w= Sni.layout();
    var r= new Reader(w.bytes(), 0, false);
    assertEquals(1, r.u32());
    r.pad(8);
    assertEquals("0{children-display=submenu}", item(r));
    int len= r.u32();
    int end= r.pos+len;
    var kids= new StringBuilder();
    while (r.pos < end){
      assertEquals("(ia{sv}av)", r.sig());
      r.pad(8);
      kids.append(item(r)).append(r.u32()).append(';');
    }
    assertEquals(w.pos, r.pos);
    assertEquals("1{label=Open Fearless}0;2{label=Quit Fearless}0;", kids.toString());
  }
  @Test void groupPropertiesListEveryItem(){
    var w= Sni.groupProperties();
    var r= new Reader(w.bytes(), 0, false);
    int len= r.u32();
    r.pad(8);
    assertEquals(w.pos-8, len);
    var seen= new StringBuilder();
    while (r.pos < w.pos){ r.pad(8); seen.append(item(r)).append(';'); }
    assertEquals("0{children-display=submenu};1{label=Open Fearless};2{label=Quit Fearless};", seen.toString());
  }
  @Test void theMenuObjectHasVersionThree(){
    var w= Sni.all(Sni.menu, null);
    var r= new Reader(w.bytes(), 0, false);
    assertEquals(w.pos-8, r.u32());
    r.pad(8);
    assertEquals("Version", r.str());
    assertEquals("u", r.sig());
    assertEquals(3, r.u32());
    assertEquals(w.pos, r.pos);
  }
  @Test void unixFdsDoNotOverwriteTheReplySerial(){
    var m= Sni.parse(msg(2, 0, 3, new Writer().str("after"), u(5, 7).andThen(s(6, ":1.5")).andThen(g("s")).andThen(u(9, 2))));
    assertEquals(7, m.replySerial());
    assertEquals(":1.5", m.fields()[6]);
    assertEquals("after", m.body().str());
  }
  @Test void fieldCodesOfTenOrMoreAreSkipped(){
    var m= Sni.parse(msg(2, 0, 3, new Writer().str("after"), u(5, 7).andThen(s(10, "ten")).andThen(h -> h.pad(8).b(255).sig("t").pad(8).u32(1).u32(2)).andThen(g("s"))));
    assertEquals(7, m.replySerial());
    assertEquals("s", m.signature());
    assertEquals("after", m.body().str());
  }
  @Test void aFieldOfAnUnknownTypeIsSkippedByItsSignature(){
    Consumer<Writer> dict= h -> h.pad(8).b(12).sig("a{sv}").array(8, e -> e.str("k").sig("(yx)").pad(8).b(1).pad(8).u32(1).u32(0));
    Consumer<Writer> bytes= h -> h.pad(8).b(13).sig("ay").array(1, e -> e.b(1).b(2).b(3));
    var m= Sni.parse(msg(2, 0, 3, new Writer().str("after"), dict.andThen(bytes).andThen(u(5, 7)).andThen(s(6, ":1.5")).andThen(g("s"))));
    assertEquals(7, m.replySerial());
    assertEquals(":1.5", m.fields()[6]);
    assertEquals("after", m.body().str());
  }
  private static List<String> served(Script script, BufferedImage icon) throws Exception{
    var log= new ArrayList<String>();
    var tray= new Tray(icon, () -> log.add("open"), () -> log.add("quit")){
      @Override void watched(boolean present){ log.add("tray "+present); }
      @Override void menuAt(Point at){ log.add("menu "+at.x+","+at.y); }
    };
    var dir= Files.createTempDirectory("sni");
    var socket= dir.resolve("bus");
    try (var server= ServerSocketChannel.open(StandardProtocolFamily.UNIX)){
      server.bind(UnixDomainSocketAddress.of(socket));
      var bus= new FutureTask<Void>(() -> { try (var c= server.accept()){ script.with(c); } return null; });
      Thread.startVirtualThread(bus);
      Sni.serve(socket, tray, icon);
      bus.get();
      return log;
    }
    finally{ Files.deleteIfExists(socket); Files.delete(dir); }
  }
  interface Script{ void with(SocketChannel c) throws IOException; }
  @Test void aFakeBusDrivesTheItemUntilTheBusCloses() throws Exception{
    if (!Fs.isLinux()){ return; }
    var icon= new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
    assertEquals(List.of("tray true", "open", "open", "open", "menu 5,6", "menu 7,8", "quit", "tray false", "tray false"), served(c -> busScript(c, icon), icon));
  }
  @Test void aWatcherThatComesLaterGetsTheItem() throws Exception{
    if (!Fs.isLinux()){ return; }
    assertEquals(List.of("tray false", "tray true", "tray false"), served(SniTest::lateWatcherScript, new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB)));
  }
  @Test void aWatcherThatRefusesTheItemIsNoTray() throws Exception{
    if (!Fs.isLinux()){ return; }
    assertEquals(List.of("tray false", "tray false"), served(SniTest::refusingWatcherScript, new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB)));
  }
  private static void flush() throws Exception{ for (var i= 0; i < 5; i += 1){ SwingUtilities.invokeAndWait(() -> {}); } }
  @Test void theIconIsInTheTrayOrInTheCorner() throws Exception{
    if (Fs.isMac()){ return; }
    var tray= new Tray(new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB), () -> {}, () -> {});
    var icons= (IntSupplier)() -> SystemTray.isSupported() ? SystemTray.getSystemTray().getTrayIcons().length : 0;
    tray.watched(false);
    flush();
    assertEquals(SystemTray.isSupported() ? 1 : 0, icons.getAsInt());
    assertEquals(!SystemTray.isSupported(), tray.corner.isVisible());
    if (SystemTray.isSupported()){
      SystemTray.getSystemTray().remove(SystemTray.getSystemTray().getTrayIcons()[0]);
      flush();
      assertEquals(1, icons.getAsInt());
    }
    tray.watched(true);
    flush();
    assertEquals(0, icons.getAsInt());
    assertFalse(tray.corner.isVisible());
  }
  private static void busScript(SocketChannel c, BufferedImage icon) throws IOException{
    hello(c);
    Sni.write(c, msg(4, 0, 2, new Writer().str(":1.7"), busSignal("NameAcquired").andThen(s(6, ":1.7")).andThen(g("s"))));
    hasWatcher(c, true);
    var register= Sni.next(c);
    assertEquals("RegisterStatusNotifierItem", register.member());
    assertEquals("org.kde.StatusNotifierWatcher", register.fields()[6]);
    assertEquals(Sni.itemPath, register.body().str());
    Sni.write(c, msg(1, 0, 10, new Writer().str("org.kde.StatusNotifierItem"), fromWatcher(Sni.itemPath, "GetAll", "s")));
    var all= answer(c, 2, 10);
    assertEquals("a{sv}", all.signature());
    assertArrayEquals(Sni.all(Sni.itemPath, icon).bytes(), Arrays.copyOfRange(all.body().buf, all.body().pos, all.body().buf.length));
    Sni.write(c, msg(2, 0, 4, new Writer(), u(5, register.serial()).andThen(s(7, ":1.9"))));
    Sni.write(c, msg(1, 1, 11, clicked(1), fromWatcher(Sni.menu, "Event", "isvu")));
    Sni.write(c, msg(1, 0, 12, clicked(1), fromWatcher(Sni.menu, "Event", "isvu")));
    answer(c, 2, 12);
    Sni.write(c, msg(1, 0, 18, new Writer().array(4, w -> w.u32(0).u32(1)), fromWatcher(Sni.menu, "AboutToShowGroup", "ai")));
    var shown= answer(c, 2, 18);
    assertEquals("aiai", shown.signature());
    assertEquals(0, shown.body().u32());
    assertEquals(0, shown.body().u32());
    Sni.write(c, msg(1, 0, 19, new Writer().array(8, w -> w.pad(8).u32(2).str("hovered").sig("s").str("").u32(0).pad(8).u32(1).str("clicked").sig("s").str("").u32(0)), fromWatcher(Sni.menu, "EventGroup", "a(isvu)")));
    var group= answer(c, 2, 19);
    assertEquals("ai", group.signature());
    assertEquals(0, group.body().u32());
    Sni.write(c, msg(1, 0, 13, new Writer().str("com.canonical.dbusmenu").str("Version"), fromWatcher(Sni.menu, "Get", "ss")));
    var version= answer(c, 2, 13);
    assertEquals("v", version.signature());
    assertEquals("u", version.body().sig());
    assertEquals(3, version.body().u32());
    Sni.write(c, msg(1, 0, 14, new Writer().str("com.canonical.dbusmenu").str("Id"), fromWatcher(Sni.menu, "Get", "ss")));
    assertEquals("org.freedesktop.DBus.Error.UnknownProperty", answer(c, 3, 14).error());
    Sni.write(c, msg(1, 0, 15, new Writer().u32(3), fromWatcher(Sni.menu, "Event", "i")));
    assertEquals("org.freedesktop.DBus.Error.UnknownMethod", answer(c, 3, 15).error());
    Sni.write(c, msg(1, 0, 20, new Writer().u32(5).u32(6), fromWatcher(Sni.itemPath, "Activate", "ii")));
    answer(c, 2, 20);
    Sni.write(c, msg(1, 0, 21, new Writer().u32(7).u32(8), fromWatcher(Sni.itemPath, "ContextMenu", "ii")));
    answer(c, 2, 21);
    Sni.write(c, msg(4, 0, 16, new Writer().str("org.kde.StatusNotifierWatcher").str(":1.9").str(""), fromWatcher("/x", "NameOwnerChanged", "sss")));
    Sni.write(c, msg(1, 0, 17, clicked(2), fromWatcher(Sni.menu, "Event", "isvu")));
    answer(c, 2, 17);
    Sni.write(c, msg(4, 0, 5, new Writer().str("org.kde.StatusNotifierWatcher").str(":1.9").str(""), busSignal("NameOwnerChanged").andThen(g("sss"))));
  }
  private static void hello(SocketChannel c) throws IOException{
    assertEquals("\0AUTH EXTERNAL "+hex(""+Files.getAttribute(Path.of("/proc/self"), "unix:uid")), Sni.line(c));
    Sni.write(c, "OK 0123456789abcdef\r\n".getBytes(StandardCharsets.UTF_8));
    assertEquals("BEGIN", Sni.line(c));
    var hello= Sni.next(c);
    assertEquals("Hello", hello.member());
    Sni.write(c, msg(2, 0, 1, new Writer().str(":1.7"), fromBus(hello).andThen(g("s"))));
  }
  private static void lateWatcherScript(SocketChannel c) throws IOException{
    hello(c);
    hasWatcher(c, false);
    Sni.write(c, msg(4, 0, 5, new Writer().str("org.kde.StatusNotifierWatcher").str("").str(":1.9"), busSignal("NameOwnerChanged").andThen(g("sss"))));
    var register= Sni.next(c);
    assertEquals("RegisterStatusNotifierItem", register.member());
    Sni.write(c, msg(2, 0, 4, new Writer(), u(5, register.serial()).andThen(s(7, ":1.9"))));
  }
  private static void refusingWatcherScript(SocketChannel c) throws IOException{
    hello(c);
    hasWatcher(c, true);
    var register= Sni.next(c);
    Sni.write(c, msg(3, 0, 4, new Writer().str("no"), u(5, register.serial()).andThen(s(4, "org.freedesktop.DBus.Error.ServiceUnknown")).andThen(s(7, ":1.9")).andThen(g("s"))));
  }
  private static void hasWatcher(SocketChannel c, boolean has) throws IOException{
    var match= Sni.next(c);
    assertEquals("AddMatch", match.member());
    assertEquals("type='signal',sender='org.freedesktop.DBus',member='NameOwnerChanged',arg0='org.kde.StatusNotifierWatcher'", match.body().str());
    Sni.write(c, msg(2, 0, 3, new Writer(), fromBus(match)));
    var ask= Sni.next(c);
    assertEquals("NameHasOwner", ask.member());
    assertEquals("org.kde.StatusNotifierWatcher", ask.body().str());
    Sni.write(c, msg(2, 0, 30, new Writer().u32(has ? 1 : 0), fromBus(ask).andThen(g("b"))));
  }
  private static Msg answer(SocketChannel c, int type, int serial) throws IOException{
    var m= Sni.next(c);
    assertEquals(type, m.type());
    assertEquals(serial, m.replySerial());
    assertEquals(":1.9", m.fields()[6]);
    return m;
  }
  private static Writer clicked(int id){ return new Writer().u32(id).str("clicked").sig("s").str("").u32(0); }
  private static String hex(String s){ return HexFormat.of().formatHex(s.getBytes(StandardCharsets.UTF_8)); }
  private static Consumer<Writer> fromBus(Msg m){ return u(5, m.serial()).andThen(s(6, ":1.7")).andThen(s(7, "org.freedesktop.DBus")); }
  private static Consumer<Writer> busSignal(String member){ return s(1, "/org/freedesktop/DBus").andThen(s(2, "org.freedesktop.DBus")).andThen(s(3, member)).andThen(s(7, "org.freedesktop.DBus")); }
  private static Consumer<Writer> fromWatcher(String path, String member, String sig){ return s(1, path).andThen(s(3, member)).andThen(s(6, ":1.7")).andThen(s(7, ":1.9")).andThen(g(sig)); }
  private static byte[] msg(int type, int flags, int serial, Writer body, Consumer<Writer> fields){
    return new Writer().b('l').b(type).b(flags).b(1).u32(body.pos).u32(serial).array(8, fields).pad(8).append(body).bytes();
  }
  private static Consumer<Writer> s(int code, String v){ return h -> h.pad(8).b(code).sig(code == 1 ? "o" : "s").str(v); }
  private static Consumer<Writer> u(int code, int v){ return h -> h.pad(8).b(code).sig("u").u32(v); }
  private static Consumer<Writer> g(String sig){ return h -> h.pad(8).b(8).sig("g").sig(sig); }
  private static String item(Reader r){
    var id= r.u32();
    int len= r.u32();
    r.pad(8);
    int end= r.pos+len;
    var sb= new StringBuilder().append(id).append('{');
    while (r.pos < end){
      r.pad(8);
      var key= r.str();
      assertEquals("s", r.sig());
      sb.append(key).append('=').append(r.str());
    }
    return sb.append('}').toString();
  }
  private static String pixmaps(Reader r){
    int len= r.u32();
    r.pad(8);
    int end= r.pos+len;
    var sb= new StringBuilder("[");
    while (r.pos < end){
      r.pad(8);
      int width= r.u32(), height= r.u32(), bytes= r.u32();
      sb.append(width).append('x').append(height).append(':');
      for (int i= 0; i<bytes; i += 1){ sb.append(i>0 && i%4==0 ? " " : "").append(String.format(Locale.ROOT, "%02x", r.b())); }
    }
    assertEquals(end, r.pos);
    return sb.append(']').toString();
  }
}
