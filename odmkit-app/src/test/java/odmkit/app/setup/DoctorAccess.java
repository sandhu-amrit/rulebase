package odmkit.app.setup;

import java.nio.file.Path;

/** Lets tests outside the package reach Doctor's package-private checks. */
public final class DoctorAccess {
  private DoctorAccess() {}

  public static String unsuitableJdk(Path javaHome, Path odm) {
    return Doctor.unsuitableJdk(javaHome, odm);
  }

  public static boolean marked(Path file) {
    return Doctor.markedFromInternet(file);
  }
}
