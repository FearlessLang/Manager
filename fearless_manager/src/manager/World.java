package manager;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/// What the design FearlessProject gives to fearlessManager, and the programs that fearlessManager starts.
public interface World{
  record Proj(Path folder, Info info){
    String kind(){ return info.get("kind").text(); }
    Info mounts(){ return info.get("mounts"); }
    Info attenuators(){ return info.get("attenuators"); }
  }
  interface Child{
    void terminate();
    void input(Path file);
  }
  void compile(Proj p);
  Child startCompile(Proj p, Consumer<byte[]> output, Runnable ended);
  Child startRun(Proj p, String main, Map<String,Path> mounted, Optional<Path> input, Consumer<byte[]> output, Runnable ended);
  void checkCanRun(Proj p, String main);
  Info packagesInfo(Proj p);
  Optional<String> info(Proj p, String pkg);
  String infoBase();
  List<String> claims(Proj p, String extension);
  List<String> claimedExtensions(Proj p);
  Path claimIconFile(Proj p, String main, String extension);
  Map<String,List<Path>> iconLines(List<Proj> code);
  Path assetFile(String type);
  void chooseExtensions(Proj p, List<Proj> all);
  void createShortcuts(Proj p);
  void startReconcile();
  boolean thisVersionHoldsFearless();
}
