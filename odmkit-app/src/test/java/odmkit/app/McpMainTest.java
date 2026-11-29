package odmkit.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import odmkit.app.mcp.McpMain;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class McpMainTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Test
  void answersAnMcpSessionAndWritesOnlyProtocolMessages() throws Exception {
    String requests =
        String.join(
            "\n",
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},\"clientInfo\":{\"name\":\"test\",\"version\":\"1\"}}}",
            "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}",
            "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}",
            "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"odmkit_version\",\"arguments\":{}}}",
            "");
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    // The input ends after the last request; serve() returns once the answers are written.
    SlowInput in = new SlowInput(requests.getBytes(StandardCharsets.UTF_8), Duration.ofSeconds(2));
    McpMain.serve(in, out);

    List<String> lines = out.toString(StandardCharsets.UTF_8).lines().toList();
    assertTrue(lines.size() >= 3, "expected three responses, got: " + lines);
    for (String line : lines) {
      Map<?, ?> message = JSON.readValue(line, Map.class);
      assertEquals("2.0", message.get("jsonrpc"), "not a protocol message: " + line);
    }
    String all = String.join("\n", lines);
    assertTrue(all.contains("\"odmkit_version\""), "tools/list lists the tool");
    assertTrue(all.contains("\"version\":\"" + Version.get() + "\""), "tools/call returns the version");
  }

  /** Delivers the bytes, then waits before signalling the end, so the server can answer first. */
  private static final class SlowInput extends ByteArrayInputStream {
    private final Duration linger;
    private boolean waited;

    SlowInput(byte[] bytes, Duration linger) {
      super(bytes);
      this.linger = linger;
    }

    @Override
    public synchronized int read(byte[] b, int off, int len) {
      int n = super.read(b, off, len);
      if (n < 0 && !waited) {
        waited = true;
        try {
          Thread.sleep(linger.toMillis());
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
      return n;
    }
  }
}
