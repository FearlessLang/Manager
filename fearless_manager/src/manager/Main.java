package manager;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.stream.Stream;

import fileSupport.NativeLocaleForcer;

public final class Main{
  public static void main(String[] args) throws Exception{
    NativeLocaleForcer.nonReparenting();
    var root= Stream.iterate(Deployed.program("fearlessManager"), Objects::nonNull, Path::getParent).filter(a -> Files.isDirectory(a.resolve("fearless_projects"))).findFirst().orElseThrow(() -> new Error("Broken Environment"));
    try{ new Server(root).run(server -> new Deployed(server, root.resolve("manager"))); }
    catch (Throwable t){ t.printStackTrace(); System.exit(1); }
    System.exit(0);
  }
}
