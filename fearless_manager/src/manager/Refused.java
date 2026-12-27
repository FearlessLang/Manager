package manager;

import java.io.UncheckedIOException;
import java.util.function.Supplier;

import userMessages.UserError;

public final class Refused extends RuntimeException{
  private static final long serialVersionUID= 1L;
  public Refused(String text){ super(text); }
  static <R> R refusing(Supplier<R> f){
    try{ return f.get(); }
    catch (UserError e){ throw new Refused(e.getMessage()); }
    catch (UncheckedIOException e){ throw new Refused("A file operation failed.\n"+e.getCause()); }
  }
  public static void check(boolean ok, String text){ if (!ok){ throw new Refused(text); } }
}
