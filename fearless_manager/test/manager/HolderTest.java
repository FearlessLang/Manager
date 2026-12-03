package manager;

import static java.nio.charset.StandardCharsets.UTF_16LE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.ProcessBuilder.Redirect;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import tools.Fs;
import utils.Push;

/// Holder on the desktop of the current desk:
/// on Windows keys of the registry of the current user that only this test uses, on Linux a desktop made of the folders of a test,
/// on macOS bundles that only this test registers in Launch Services. Launch Services gives no file to a bundle of a temporary folder: the bundles are in the home folder.
final class HolderTest{
  private static final String ext= ".fmanagerprobe";
  private static final String classes= "HKEY_CURRENT_USER\\Software\\Classes\\";
  private static final String choice= "HKEY_CURRENT_USER\\Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\FileExts\\"+ext;
  @TempDir Path tmp;
  private Map<String,String> env(){
    return Map.of("XDG_DATA_HOME", tmp.resolve("home").toString(), "XDG_DATA_DIRS", tmp.resolve("sys").toString(),
      "XDG_CONFIG_HOME", tmp.resolve("config").toString(), "XDG_CONFIG_DIRS", tmp.resolve("etc").toString(), "XDG_CURRENT_DESKTOP", "");
  }
  private static final String lsregister= "/System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister";
  private static final String plist= """
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
<key>CFBundleExecutable</key><string>%s</string>
<key>CFBundleIdentifier</key><string>%s</string>
<key>CFBundlePackageType</key><string>APPL</string>
<key>CFBundleVersion</key><string>1</string>
<key>CFBundleDocumentTypes</key><array><dict><key>CFBundleTypeRole</key><string>Viewer</string><key>LSHandlerRank</key><string>Owner</string><key>LSItemContentTypes</key><array><string>fmanagerprobe.type</string></array></dict></array>
<key>UTExportedTypeDeclarations</key><array><dict><key>UTTypeIdentifier</key><string>fmanagerprobe.type</string><key>UTTypeConformsTo</key><array><string>public.data</string></array>
<key>UTTypeTagSpecification</key><dict><key>public.filename-extension</key><array><string>fmanagerprobe</string></array></dict></dict></array>
</dict></plist>
""";
  private static void run(List<String> command){
    var p= Fs.of(new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(Redirect.DISCARD)::start);
    try{ p.waitFor(); }
    catch (InterruptedException e){ throw new AssertionError(e); }
  }
  private static void reg(String... args){ run(Push.of("reg", List.of(args))); }
  private static Path bundle(String name){ return Path.of(System.getProperty("user.home"), "fmanagerprobe_"+name+".app"); }
  private static void registered(String name, Path command){
    var contents= bundle(name).resolve("Contents");
    Fs.writeUtf8(contents.resolve("Info.plist"), plist.formatted("fmanagerprobe_"+name, "fmanagerprobe."+name));
    var script= contents.resolve("MacOS").resolve("fmanagerprobe_"+name);
    Fs.writeUtf8(script, "#!/bin/sh\nexec '"+command+"' FearlessCommandOpened\n");
    assertTrue(script.toFile().setExecutable(true));
    run(List.of(lsregister, "-f", bundle(name).toString()));
  }
  private static void unregistered(String name){
    if (!Files.exists(bundle(name))){ return; }
    run(List.of(lsregister, "-u", bundle(name).toString()));
    Fs.rmTree(bundle(name));
  }
  /// A value of the registry: an argument with double quotes does not reach reg as it is, so the value goes through a file.
  private void set(String key, String name, String data){
    var file= tmp.resolve("probe.reg");
    var shown= name.isEmpty() ? "@" : "\""+name+"\"";
    var text= "﻿Windows Registry Editor Version 5.00\r\n\r\n["+key+"]\r\n"+shown+"=\""+data.replace("\\", "\\\\").replace("\"", "\\\"")+"\"\r\n";
    Fs.ofV(() -> Files.write(file, text.getBytes(UTF_16LE)));
    reg("import", file.toString());
  }
  @AfterEach void cleanUp(){
    if (Fs.isMac()){ List.of("ours", "other").forEach(HolderTest::unregistered); }
    if (!Fs.isWindows()){ return; }
    for (var key : List.of(classes+ext, classes+"fmanagerprobe.ours", classes+"fmanagerprobe.other", choice)){ reg("delete", key, "/f"); }
  }
  private boolean holds(Path program){ return Fs.isWindows() || Fs.isMac() ? Holder.holds(program, ext) : Holder.linux(program, ext, env()::get); }
  /// The desk opens the files of the extension with a program whose name is name, and that program starts command.
  private void opens(String name, Path command){
    if (Fs.isWindows()){
      set(classes+"fmanagerprobe."+name+"\\shell\\open\\command", "", "\""+command+"\" \"%1\"");
      set(classes+ext, "", "fmanagerprobe."+name);
      return;
    }
    if (Fs.isMac()){ registered(name, command); return; }
    Fs.writeUtf8(tmp.resolve("home").resolve("mime").resolve("globs2"), "50:application/x-probe:*"+ext+"\n");
    Fs.writeUtf8(tmp.resolve("home").resolve("applications").resolve(name+".desktop"), "[Desktop Entry]\nTryExec="+command+"\nMimeType=application/x-probe;\n");
  }
  /// The person chooses the program whose name is name for the files of the extension.
  /// Launch Services reads the choice of a person only when its daemon starts: on macOS the program whose name is name is the only one left with the extension.
  private void prefers(String name, Path command){
    if (Fs.isMac()){
      List.of("ours", "other").forEach(HolderTest::unregistered);
      registered(name, command);
      return;
    }
    if (Fs.isWindows()){
      set(classes+"fmanagerprobe."+name+"\\shell\\open\\command", "", "\""+command+"\" \"%1\"");
      set(choice+"\\UserChoice", "ProgId", "fmanagerprobe."+name);
      return;
    }
    Fs.writeUtf8(tmp.resolve("sys").resolve("applications").resolve(name+".desktop"), "[Desktop Entry]\nTryExec="+command+"\n");
    Fs.writeUtf8(tmp.resolve("config").resolve("mimeapps.list"), "[Default Applications]\napplication/x-probe="+name+".desktop\n");
  }
  @Test void theReadOfTheHolderTakesTheLockOfAReconcile() throws java.io.IOException{
    Fs.ensureDir(Holder.sharedFolder());
    try (var ch= java.nio.channels.FileChannel.open(Holder.sharedFolder().resolve("fearlessAssociations.lock"), java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE)){
      ch.lock();
      org.junit.jupiter.api.Assertions.assertThrows(java.nio.channels.OverlappingFileLockException.class, () -> Holder.holds(tmp.resolve("fearlessOnClick"), ext));
    }
    Holder.holds(tmp.resolve("fearlessOnClick"), ext);
    assertFalse(Files.exists(Holder.sharedFolder().resolve("fearlessAssociations.lock")));
  }
  /// The first of two processes on fearlessAssociations.lock: holds the lock from the file held to the file release.
  static void main(String[] args){
    var signals= Path.of(args[0]);
    while (Holder.locked(() -> heldUntilReleased(signals)).isEmpty()){}
  }
  private static boolean heldUntilReleased(Path signals){
    Fs.ofV(() -> Files.createFile(signals.resolve("held")));
    until(() -> Files.exists(signals.resolve("release")));
    return true;
  }
  private static void until(java.util.function.BooleanSupplier ok){
    try{ for (var i= 0; !ok.getAsBoolean(); i += 1){ assertTrue(i < 1500); Thread.sleep(20); } }
    catch (InterruptedException e){ throw new AssertionError(e); }
  }
  @Test void theLockOfTheReadExcludesAnotherProcessUntilTheEnd() throws Exception{
    Fs.ensureDir(Holder.sharedFolder());
    var file= Holder.sharedFolder().resolve("fearlessAssociations.lock");
    var jvm= Path.of(System.getProperty("java.home"), "bin", "java").toString();
    var first= new ProcessBuilder(jvm, "-ea", "-cp", System.getProperty("java.class.path"), HolderTest.class.getName(), tmp.toString()).inheritIO().start();
    until(() -> Files.exists(tmp.resolve("held")));
    try (var ch= java.nio.channels.FileChannel.open(file, java.nio.file.StandardOpenOption.WRITE)){ org.junit.jupiter.api.Assertions.assertNull(ch.tryLock(Long.MAX_VALUE - 1, 1, false)); }
    Files.createFile(tmp.resolve("release"));
    Holder.holds(tmp.resolve("fearlessOnClick"), ext);
    assertEquals(0, first.waitFor());
    assertFalse(Files.exists(file));
  }
  @Test void theProgramThatTheDeskStartsForAnExtensionHoldsThatExtension(){
    var ours= tmp.resolve("programs").resolve("fearlessOnClick");
    var other= tmp.resolve("other programs").resolve("fearlessOnClick");
    assertFalse(holds(ours));
    opens("ours", ours);
    assertTrue(holds(ours));
    assertFalse(holds(other));
    prefers("other", other);
    assertEquals(List.of(false, true), List.of(holds(ours), holds(other)));
  }
}
