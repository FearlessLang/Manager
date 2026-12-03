package manager;

public final class Main{
  public static void main(String[] args) throws Exception{
    var root= Deployed.appDir().getParent().getParent();
    new Server(root).run(server -> new Deployed(server, root.resolve("manager")));
    System.exit(0);
  }
}
