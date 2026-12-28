package manager;

import java.awt.GraphicsEnvironment;
import java.lang.ProcessBuilder.Redirect;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import io.github.humbleui.skija.Data;
import io.github.humbleui.skija.EncoderPNG;
import io.github.humbleui.skija.ImageInfo;
import io.github.humbleui.skija.Surface;
import io.github.humbleui.skija.svg.SVGDOM;
import io.github.humbleui.skija.svg.SVGLength;

import fileassociations.Extension;
import fileassociations.FamilyId;
import fileassociations.FileAssociations;
import fileassociations.FileAssociations.Svg;
import fileassociations.FileAssociations.Wrong;
import fileassociations.FilePath;
import fileassociations.IconAssociation;
import fileassociations.Objective;
import tools.Fs;
import userMessages.UserError;

final class Reconciliator{
  @SuppressWarnings("serial") private static final class PersonSaidNo extends RuntimeException{}
  @SuppressWarnings("serial") private static final class NoOpener extends RuntimeException{}
  @SuppressWarnings("serial") static final class WrongExtension extends RuntimeException{
    final String extension;
    WrongExtension(String extension, String problem){ super(problem); this.extension= extension; }
  }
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
      (_, o) -> new WrongExtension(o.extension().name(), "Fearless can not open the files with the extension \""+o.extension()+"\": they start programs, or they are documents that belong to a program chosen by the person."),
      (_, o, wrong) -> new WrongExtension(o.extension().name(), "The image of the icon of the extension \""+o.extension()+"\" "+problem(wrong)+".\nAn icon must be a square PNG image, or an SVG image with a square viewBox."),
      IllegalStateException::new,
      NoOpener::new,
      Reconciliator::svg,
      os -> ask.test(os.stream().map(o -> o.extension().name()).toList()));
  }
  private static String problem(Wrong wrong){
    return switch (wrong){
      case missing, unreadable -> "can not be read";
      case neitherSvgNorPng -> "is neither a PNG image nor an SVG image";
      case undecodable -> "is broken";
      case notSquare -> "is not square";
    };
  }
  static Optional<Svg> svg(Path file){
    var bytes= Fs.of(() -> Files.readAllBytes(file));
    try (var data= Data.makeFromBytes(bytes); var dom= new SVGDOM(data); var root= dom.getRoot()){
      return Optional.ofNullable(root.getViewBox()).map(box -> new Svg(box.getWidth(), box.getHeight(), side -> png(bytes, side)));
    }
    catch (RuntimeException _){ return Optional.empty(); }
  }
  private static byte[] png(byte[] svg, int side){
    try (var data= Data.makeFromBytes(svg); var dom= new SVGDOM(data); var root= dom.getRoot(); var surface= Surface.makeRaster(ImageInfo.makeN32Premul(side, side))){
      root.setWidth(new SVGLength(side)).setHeight(new SVGLength(side));
      dom.setContainerSize(side, side).render(surface.getCanvas());
      try (var image= surface.makeImageSnapshot(); var png= EncoderPNG.encode(image)){ return png.getBytes(); }
    }
  }
  private static String notAble(List<Path> notWritable, List<String> blocked){
    var what= blocked.isEmpty() ? "" : " with the extensions "+blocked.stream().map(e -> "\""+e+"\"").collect(Collectors.joining(", "));
    var where= notWritable.stream().map(p -> "\n"+Desk.tagged(p)).collect(Collectors.joining());
    return "The desktop does not let Fearless change which program opens the files"+what+"."+(where.isEmpty() ? "" : "\nThese files can not be written:"+where);
  }
  void start(Runnable reconcile){ reconciles.execute(() -> shown(reconcile)); }
  void end(){ reconciles.close(); }
  void reconcile(Map<String,Path> icons, Set<String> asked, Runnable again){
    try{ reconciled(icons, asked); }
    catch (PersonSaidNo _){}
    catch (NoOpener _){ Thread.ofPlatform().daemon().start(() -> later(again)); }
  }
  void shown(Runnable step){
    try{ step.run(); }
    catch (Refused e){ show.accept(e.getMessage()); }
    catch (RuntimeException | Error e){ show.accept(UserError.crash(e)); }
  }
  private void later(Runnable again){
    try{ do{ Thread.sleep(2000); } while (noOpener()); }
    catch (InterruptedException e){ throw new Error(e); }
    again.run();
  }
  private boolean noOpener(){
    try{ library.associations(); return false; }
    catch (NoOpener _){ return true; }
  }
  private void reconciled(Map<String,Path> icons, Set<String> asked){
    if (GraphicsEnvironment.isHeadless()){ return; }
    var all= library.associations();
    copies(all, program).forEach(Reconciliator::quitCopy);
    library.releaseExtensions(familyId, unclaimed(all, icons.keySet()));
    var ours= ours(all, icons.keySet());
    var silent= objectives(icons, ours.stream());
    try{ library.setExtensions(familyId, silent, objectives(icons, asked.stream().filter(e -> !ours.contains(e)))); }
    catch (RuntimeException e){
      library.setExtensions(familyId, silent, List.of());
      throw e;
    }
  }
  static Stream<Path> copies(List<IconAssociation> all, Path program){ return opening(all, "fearless").map(FilePath::javaPath).filter(p -> Files.exists(p) && !Fs.of(() -> Files.isSameFile(p, program))); }
  static Set<String> ours(List<IconAssociation> all, Set<String> claimed){
    return claimed.stream().filter(e -> fearlessExtension.matcher(e).matches() || opening(all, e).findAny().isPresent()).collect(Collectors.toSet());
  }
  static List<Extension> unclaimed(List<IconAssociation> all, Set<String> claimed){
    return all.stream().filter(a -> a.familyId().equals(familyId)).map(IconAssociation::extension).filter(e -> !claimed.contains(e.name())).distinct().toList();
  }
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
