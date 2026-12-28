package manager;

import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public interface World{
  record Proj(Info info){
    Path folder(){ return Desk.path(info.get("path").text()); }
    String kind(){ return info.get("kind").text(); }
    Info mounts(){ return info.get("mounts"); }
    Info attenuators(){ return info.get("attenuators"); }
  }
  interface Child{
    void terminate();
    void input(Path file);
  }
  record Opener(Path icon, Message message){}
  void locked(Collection<Path> projects, Runnable body);
  void compile(Proj p);
  interface Output{ BooleanSupplier print(byte[] bytes); }
  Child startCompile(Proj p, Output output, Runnable ended);
  Child startRun(Proj p, String main, Map<String,Path> mounted, Optional<Path> input, Output output, Runnable ended);
  void checkCanRun(String name, Proj p, String main);
  Info packagesInfo(Proj p);
  Optional<String> info(Proj p, String pkg);
  String infoBase();
  List<String> claims(Proj p, String extension);
  String claimText(Proj p, String extension);
  Path claimIconFile(Proj p, String main, String extension);
  Map<String,List<Path>> iconLines(List<Proj> code);
  Path assetFile(String type);
  void chooseExtensions(Proj p, List<Proj> all);
  Runnable shortcuts(Proj p);
  void startReconcile(Runnable reconcile);
  void associate(Map<String,Path> icons, Set<String> asked, Runnable again);
  void endReconciles();
  void show(String error);
  void tray(Runnable open, Runnable quit);
  void pick(List<Opener> openers, Consumer<Optional<Opener>> picked);
}
