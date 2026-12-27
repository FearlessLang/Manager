package manager;

import tools.ChildJvm;
import tools.PathClassLoader;
import userMessages.UserError;

public final class CompileMain{
  public static void main(String[] args){
    ChildJvm.watchParent();
    var project= PathClassLoader.pathOf(args[0]);
    try{ Deployed.locked(PathClassLoader.pathOf(args[2]), () -> Deployed.coordinator(project).compile(project, Deployed.stdLib("base"), args[1])); }
    catch (UserError e){ System.out.print(e.getMessage().stripTrailing()+"\n"); }
    catch (Throwable t){ System.out.print(UserError.crash(t)); }
    System.out.flush();
    System.exit(0);
  }
}
