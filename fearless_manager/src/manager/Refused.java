package manager;

public final class Refused extends RuntimeException{
  private static final long serialVersionUID= 1L;
  public Refused(String text){ super(text); }
  public static void check(boolean ok, String text){ if (!ok){ throw new Refused(text); } }
}
