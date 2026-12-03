package manager;

import tools.ChildJvm;
import tools.PathClassLoader;
import userMessages.UserError;

/// The child process of a Compile: the arguments are the folder of the project, as PathClassLoader.argOf writes it, and the kind.
/// What this process prints is the output of the compile: a compile that is accepted prints nothing.
public final class CompileMain{
  public static void main(String[] args){
    ChildJvm.watchParent();
    var project= PathClassLoader.pathOf(args[0]);
    try{ Deployed.coordinator(project).compile(project, Deployed.stdLib("base"), args[1]); }
    catch (UserError e){ System.out.print(e.getMessage().stripTrailing()+"\n"); }
    catch (Throwable t){ System.out.print(UserError.crash(t)); }
    System.out.flush();
    System.exit(0);
  }
}
