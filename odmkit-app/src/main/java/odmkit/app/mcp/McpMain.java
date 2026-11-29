package odmkit.app.mcp;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import odmkit.app.Version;

/** The MCP server over stdio: the SDK's synchronous server with odmkit's tools registered. */
public final class McpMain {
  private McpMain() {}

  /** Serves until the client closes the input stream. */
  public static void serve(InputStream in, OutputStream out) throws InterruptedException {
    serve(in, out, new odmkit.app.Registry(List.of(), Map.of()));
  }

  public static void serve(InputStream in, OutputStream out, odmkit.app.Registry registry) throws InterruptedException {
    McpJsonMapper json = McpJsonDefaults.getMapper();
    CountDownLatch closed = new CountDownLatch(1);
    StdioServerTransportProvider transport =
        new StdioServerTransportProvider(json, new ClosingInput(in, closed::countDown), out);
    McpSyncServer server =
        McpServer.sync(transport)
            .serverInfo("odmkit", Version.get())
            .instructions(Tools.INSTRUCTIONS)
            .capabilities(McpSchema.ServerCapabilities.builder().tools(false).build())
            .tools(Tools.specs(registry))
            .build();
    odmkit.app.logging.FileLog.event("start", "odmkit " + Version.get() + " serving " + registry.entries().size() + " decision service(s)");
    try {
      closed.await();
    } finally {
      server.closeGracefully();
    }
  }
}
