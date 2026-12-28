package manager;

import coordinator.Coordinator;
import tools.Fs;

public final class BaseCacheMain{
  public static void main(String[] args){
    var scratch= Deployed.stdLib("_base_scratch");
    Fs.ensureDir(scratch);
    try{ new Coordinator(){}.buildBaseCache(Deployed.stdLib("base"), scratch, Deployed.stdLib("baseCache"), false); }
    finally{ Fs.rmTree(scratch); }
  }
}
