package manager;

import java.util.List;

import coordinator.CapabilityEnvironment;
import coordinator.Coordinator;
import core.E.Literal;
import core.OtherPackages;
import naiveBackend.BackendTools;
import tools.Fs;
import tools.SourceOracle;

/// Compiles the package "base" of the installation: the build of the installation runs it once.
public final class BaseCacheMain{
  public static void main(String[] args){
    var scratch= Deployed.stdLib("_base_scratch");
    Fs.ensureDir(scratch);
    var c= new Coordinator(){
      @Override public BackendTools backendTools(String pkgName, SourceOracle oracle, OtherPackages other, List<Literal> core, CapabilityEnvironment capabilities){
        return BackendTools.of(pkgName, oracle, other, core, scratch, baseCachePath(), false, Deployed.stdLib("rt"), capabilities);
      }
    };
    try{ c.buildBaseCache(Deployed.stdLib("base"), scratch, Deployed.stdLib("baseCache")); }
    finally{ Fs.rmTree(scratch); }
  }
}
