package manager;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;

import fileassociations.FamilyId;
import fileassociations.FileAssociations;
import fileassociations.IconAssociation;
import utils.Err;

class ReconciliatorTest{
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
    assertEquals(List.of(program), Reconciliator.copies(List.of(kept(fearless, "foo"), kept(fearless, "fearless"))).toList());
    assertEquals(List.of(), Reconciliator.copies(List.of(kept(other, "fearless"), kept(fearless, "fearless"))).toList());
  }
  @Test void aCopyThatIsGoneIsNoCopy(){
    var gone= new IconAssociation(fearless, FileAssociations.extension("fearless"), Optional.of(FileAssociations.path(program.resolve("gone"))), null, fearless);
    assertEquals(List.of(), Reconciliator.copies(List.of(gone)).toList());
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
