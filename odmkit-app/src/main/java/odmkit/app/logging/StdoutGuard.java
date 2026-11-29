package odmkit.app.logging;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;

/**
 * Keeps stdout for the MCP protocol alone. {@link #install()} points {@code System.out} at stderr, so
 * a library that prints (a parser, a logging setup) can never corrupt the protocol stream. The real
 * stdout stays reachable through {@link #protocolOut()} for the transport and {@link #console()} for
 * command-line output when no server is running.
 */
public final class StdoutGuard {
  private static final OutputStream REAL_STDOUT = new FileOutputStream(FileDescriptor.out);
  private static volatile boolean installed;

  private StdoutGuard() {}

  public static synchronized void install() {
    if (installed) return;
    System.setOut(new PrintStream(new FileOutputStream(FileDescriptor.err), true, StandardCharsets.UTF_8));
    installed = true;
  }

  /** The real stdout, for the MCP transport. */
  public static OutputStream protocolOut() {
    return REAL_STDOUT;
  }

  /** The real stdout as a writer, for command-line output (help, version). */
  public static PrintWriter console() {
    return new PrintWriter(new PrintStream(REAL_STDOUT, true, StandardCharsets.UTF_8), true);
  }
}
