package odmkit.app.setup;

import java.nio.file.Path;

/** Lets tests outside the package reach Doctor's package-private checks. */
public final class DoctorAccess {
  private DoctorAccess() {}

  public static boolean marked(Path file) {
    return Doctor.markedFromInternet(file);
  }
}
