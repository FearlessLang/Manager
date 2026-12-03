package manager;

public final class Refused extends RuntimeException{
  private static final long serialVersionUID= 1L;
  public enum Err{
    messageErrorArgumentsAreNotOneMessage, messageErrorNameNotAssociatedWithBase16, messageErrorNameNotAssociatedWithAnyRegisteredProject,
    messageErrorBase16NotAssociatedWithAnyRegisteredProject, messageErrorNoInfoInFileAtBase16, messageErrorNewMetadataIsNotValid,
    messageErrorNoFearlessProjectAtPath, messageErrorProjectSameOrInsideOtherProject, messageErrorFolderTimeDoesNotChangeAtPath,
    messageErrorProjectIsBusy, messageErrorMountedProjectIsNotOfKindData, messageErrorProjectIsNotBusy, messageErrorPackageHasNoInfoFile,
    fearlessProjectErrorIsOutOfDate, fearlessProjectErrorFilesChangedDuringCompile, fearlessProjectErrorPathTimeIsInTheFuture,
    fearlessProjectErrorPackageDoesNotCompile, fearlessProjectErrorIconIsNotAnImage, fearlessProjectErrorIsNotWellShaped,
    fearlessProjectErrorPathIsInTwoPackages, fearlessProjectErrorFearFileIsInNoPackage, fearlessProjectErrorPackageNameIsNotValid,
    fearlessProjectErrorPackageNameIsReserved, fearlessProjectErrorRankFileNameIsNotValid, fearlessProjectErrorPackageHasNoRankFile,
    fearlessProjectErrorPackageHasManyRankFiles, fearlessProjectErrorRankFilesAreNotValid, fearlessProjectErrorTypeIsNotAMain,
    fearlessProjectErrorAttenuatedMainIsNotAMain, fearlessProjectErrorAttenuatorIsNotAnAttenuator, fearlessProjectErrorMountedTypeIsNotADataType,
    fearlessProjectErrorDataTypeIsNotMounted, fearlessProjectErrorIsNotOfKindCode, frontendErrorInfoFileIsNotValid, frontendErrorNoExtensionIsFree,
    internalErrorManagerNotStarted, internalErrorManagerIsQuitting
  }
  public final Err err;
  public Refused(Err err, String text){ super(text); this.err= err; }
  public static void check(boolean ok, Err err, String text){ if (!ok){ throw new Refused(err, text); } }
}
