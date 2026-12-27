package manager;

import java.awt.GraphicsEnvironment;
import java.lang.ProcessBuilder.Redirect;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import fileassociations.Extension;
import fileassociations.FamilyId;
import fileassociations.FileAssociations;
import fileassociations.FilePath;
import fileassociations.IconAssociation;
import fileassociations.Objective;
import tools.Fs;
import userMessages.UserError;

/// The design Reconciliator. The reconciles run one at a time, on a thread of their own.
final class Reconciliator{
  @SuppressWarnings("serial") private static final class PersonSaidNo extends RuntimeException{}
  @SuppressWarnings("serial") private static final class NoOpener extends RuntimeException{}
  static final FamilyId familyId= FileAssociations.familyId("fearless");
  private static final Pattern fearlessExtension= Pattern.compile("fearless|(?:fapp|ffile)[0-9]+");
  private final ExecutorService reconciles= Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().factory());
  private final Path program;
  private final Consumer<String> show;
  private final FileAssociations library;
  Reconciliator(Path program, Predicate<List<String>> ask, Consumer<String> show){
    this.program = program;
    this.show = show;
    library = new FileAssociations(
      (_, _) -> new PersonSaidNo(),
      (_, notWritable, blocked) -> new Refused(notAble(notWritable, blocked)),
      (_, o) -> new Refused("A registered fearless project claims the extension \""+o.extension()+"\".\nFearless can not open the files with that extension: they start programs, or they are documents that belong to a program chosen by the person."),
      (_, o, wrong) -> new Refused("The icon of the extension \""+o.extension()+"\" can not be used: the file "+Desk.tagged(o.picture().javaPath())+" is "+wrong+"."),
      IllegalStateException::new,
      NoOpener::new,
      _ -> Optional.empty(),
      os -> ask.test(os.stream().map(o -> o.extension().name()).toList()));
  }
  private static String notAble(List<Path> notWritable, List<String> blocked){
    var what= blocked.isEmpty() ? "" : " with the extensions "+blocked.stream().map(e -> "\""+e+"\"").collect(Collectors.joining(", "));
    var where= notWritable.stream().map(p -> "\n"+Desk.tagged(p)).collect(Collectors.joining());
    return "The desktop does not let Fearless change which program opens the files"+what+"."+(where.isEmpty() ? "" : "\nThese files can not be written:"+where);
  }
  void start(Map<String,Path> icons, Set<String> asked, Runnable ended){ reconciles.execute(() -> { shown(() -> reconcile(icons, asked)); shown(ended); }); }
  void end(){ reconciles.close(); }
  private void reconcile(Map<String,Path> icons, Set<String> asked){
    try{ reconciled(icons, asked); }
    catch (PersonSaidNo _){}
    catch (NoOpener _){ Thread.ofPlatform().daemon().start(() -> again(icons, asked)); }
  }
  void shown(Runnable step){
    try{ step.run(); }
    catch (Refused e){ show.accept(e.getMessage()); }
    catch (RuntimeException | Error e){ show.accept(UserError.crash(e)); }
  }
  private void again(Map<String,Path> icons, Set<String> asked){
    try{ Thread.sleep(2000); start(icons, asked, () -> {}); }
    catch (InterruptedException e){ throw new Error(e); }
    catch (RejectedExecutionException _){}
  }
  private void reconciled(Map<String,Path> icons, Set<String> asked){
    if (GraphicsEnvironment.isHeadless()){ return; }
    var all= library.associations();
    copies(all).filter(p -> !p.equals(program)).forEach(Reconciliator::quitCopy);
    library.releaseExtensions(familyId, unclaimed(all, icons.keySet()));
    var ours= ours(all, icons.keySet());
    var silent= objectives(icons, ours.stream());
    try{ library.setExtensions(familyId, silent, objectives(icons, asked.stream().filter(e -> !ours.contains(e)))); }
    catch (RuntimeException e){
      library.setExtensions(familyId, silent, List.of());
      throw e;
    }
  }
  static Stream<Path> copies(List<IconAssociation> all){ return opening(all, "fearless").map(FilePath::javaPath); }
  static Set<String> ours(List<IconAssociation> all, Set<String> claimed){
    return claimed.stream().filter(e -> fearlessExtension.matcher(e).matches() || opening(all, e).findAny().isPresent()).collect(Collectors.toSet());
  }
  static List<Extension> unclaimed(List<IconAssociation> all, Set<String> claimed){
    return all.stream().filter(a -> a.familyId().equals(familyId)).map(IconAssociation::extension).filter(e -> !claimed.contains(e.name())).distinct().toList();
  }
  /// The first association of an extension is the one in effect.
  private static Stream<FilePath> opening(List<IconAssociation> all, String extension){
    return all.stream().filter(a -> a.extension().name().equals(extension)).limit(1).filter(a -> a.familyId().equals(familyId)).flatMap(a -> a.program().stream());
  }
  private List<Objective> objectives(Map<String,Path> icons, Stream<String> extensions){
    return extensions.sorted().map(e -> new Objective(FileAssociations.extension(e), FileAssociations.path(program), FileAssociations.path(icons.get(e)))).toList();
  }
  private static void quitCopy(Path message){
    var start= Fs.processBuilder(List.of(message.toString(), "Quit")).redirectOutput(Redirect.DISCARD).redirectError(Redirect.DISCARD);
    try{ Fs.of(start::start).waitFor(); }
    catch (InterruptedException e){ throw new Error(e); }
  }
}
