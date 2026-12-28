package manager;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import fileassociations.FamilyId;
import fileassociations.FileAssociations;
import fileassociations.IconAssociation;
import utils.Err;

class ReconciliatorTest{
  @TempDir Path root;
  static{ Err.setUp(org.opentest4j.AssertionFailedError.class, org.junit.jupiter.api.Assertions::assertEquals, org.junit.jupiter.api.Assertions::assertTrue); }
  private static final FamilyId other= FileAssociations.familyId("other");
  private static final Path program= Path.of("").toAbsolutePath();
  private static IconAssociation kept(FamilyId f, String extension){
    return new IconAssociation(f, FileAssociations.extension(extension), Optional.of(FileAssociations.path(program)), null, f);
  }
  private static final FamilyId fearless= Reconciliator.familyId;
  @Test void onlyTheFirstAssociationOfAnExtensionIsInEffect(){
    assertEquals(Set.of("foo"), Reconciliator.ours(List.of(kept(fearless, "foo"), kept(other, "foo")), Set.of("foo")));
    assertEquals(Set.of(), Reconciliator.ours(List.of(kept(other, "foo"), kept(fearless, "foo")), Set.of("foo")));
  }
  @Test void theFearlessExtensionsAreAlwaysOurs(){
    assertEquals(Set.of("fearless", "fapp0", "ffile1234"), Reconciliator.ours(List.of(), Set.of("fearless", "fapp0", "ffile1234", "fapp", "ffilex", "foo")));
  }
  @Test void eachExtensionThatNoMainClaimsIsReleasedAlsoWhenAnotherProgramOpensIt(){
    var all= List.of(kept(fearless, "fearless"), kept(other, "foo"), kept(fearless, "foo"), kept(other, "bar"), kept(fearless, "fapp3"));
    assertEquals(List.of(FileAssociations.extension("foo"), FileAssociations.extension("fapp3")), Reconciliator.unclaimed(all, Set.of("fearless")));
  }
  @Test void theCopyOfFearlessIsTheProgramThatOpensTheProjectFiles(){
    assertEquals(List.of(program), Reconciliator.copies(List.of(kept(fearless, "foo"), kept(fearless, "fearless")), root).toList());
    assertEquals(List.of(), Reconciliator.copies(List.of(kept(other, "fearless"), kept(fearless, "fearless")), root).toList());
  }
  @Test void theRunningFearlessIsNoCopyAlsoUnderAnotherPath() throws IOException{
    var link= ManagerTest.link(root.resolve("link"), program);
    assertEquals(List.of(), Reconciliator.copies(List.of(kept(fearless, "fearless")), link).toList());
  }
  @Test void aCopyThatIsGoneIsNoCopy(){
    var gone= new IconAssociation(fearless, FileAssociations.extension("fearless"), Optional.of(FileAssociations.path(program.resolve("gone"))), null, fearless);
    assertEquals(List.of(), Reconciliator.copies(List.of(gone), root).toList());
  }
  @Test void anSvgIconIsDrawnAtEachSize() throws IOException{
    var file= root.resolve("half.svg");
    Files.writeString(file, "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 48 48\"><path fill=\"#ff0000\" d=\"M0 0H48V24H0Z\"/></svg>");
    var svg= Reconciliator.svg(file).orElseThrow();
    assertEquals(List.of(48d, 48d), List.of(svg.width(), svg.height()));
    for (var side : List.of(16, 48, 1024)){
      var image= ImageIO.read(new ByteArrayInputStream(svg.png().apply(side)));
      assertEquals(List.of(side, side, 0xffff0000, 0xffff0000, 0, 0), List.of(image.getWidth(), image.getHeight(), image.getRGB(0, 0), image.getRGB(side-1, side/2-1), image.getRGB(0, side/2), image.getRGB(side-1, side-1)));
    }
  }
  @Test void aBrokenSvgIconIsNotDrawn() throws IOException{
    var file= root.resolve("broken.svg");
    for (var broken : List.of("", "not an image", "<html/>", "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 48 48\">", "<svg xmlns=\"http://www.w3.org/2000/svg\"/>")){
      Files.writeString(file, broken);
      assertEquals(Optional.empty(), Reconciliator.svg(file), broken);
    }
  }
  @Test void aStepThatIsRefusedOrFailsIsShown(){
    var shown= new ArrayList<String>();
    var r= new Reconciliator(program, _ -> true, shown::add);
    r.shown(() -> {});
    assertEquals(List.of(), shown);
    r.shown(() -> { throw new Refused("no shortcut"); });
    assertEquals(List.of("no shortcut"), shown);
    r.shown(() -> { throw new IllegalStateException("broken"); });
    Err.strCmp("[###]broken[###]", shown.getLast());
    r.end();
  }
}
