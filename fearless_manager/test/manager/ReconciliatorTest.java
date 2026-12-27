package manager;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;

import fileassociations.FamilyId;
import fileassociations.FileAssociations;
import fileassociations.IconAssociation;

class ReconciliatorTest{
  private static final FamilyId other= FileAssociations.familyId("other");
  private static final Path program= Path.of("programs", "fearlessMessage").toAbsolutePath();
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
}
