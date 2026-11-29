package odmkit.app.mcp;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

/** Runs a callback once the wrapped stream reaches its end: the client has gone away. */
final class ClosingInput extends FilterInputStream {
  private final Runnable onEnd;
  private boolean ended;

  ClosingInput(InputStream in, Runnable onEnd) {
    super(in);
    this.onEnd = onEnd;
  }

  @Override
  public int read() throws IOException {
    int b = super.read();
    if (b < 0) end();
    return b;
  }

  @Override
  public int read(byte[] buffer, int offset, int length) throws IOException {
    int n = super.read(buffer, offset, length);
    if (n < 0) end();
    return n;
  }

  @Override
  public void close() throws IOException {
    end();
    super.close();
  }

  private synchronized void end() {
    if (!ended) {
      ended = true;
      onEnd.run();
    }
  }
}
