package odmkit.changes.apply;

/** A process that stays alive while a test needs a lock held by another running odmkit. */
public final class Sleeper {
  private Sleeper() {}

  public static void main(String[] args) throws InterruptedException {
    Thread.sleep(60_000);
  }
}
