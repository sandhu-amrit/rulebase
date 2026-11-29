package odmkit.app.mcp;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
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
  static final String INSTRUCTIONS =
      "odmkit answers questions about IBM ODM rule projects and carries rule changes from requirement"
          + " to hand-off. Every answer cites its source files.";

  private McpMain() {}

  /** Serves until the client closes the input stream. */
  public static void serve(InputStream in, OutputStream out) throws InterruptedException {
    McpJsonMapper json = McpJsonDefaults.getMapper();
    CountDownLatch closed = new CountDownLatch(1);
    StdioServerTransportProvider transport =
        new StdioServerTransportProvider(json, new ClosingInput(in, closed::countDown), out);
    McpSyncServer server =
        McpServer.sync(transport)
            .serverInfo("odmkit", Version.get())
            .instructions(INSTRUCTIONS)
            .capabilities(McpSchema.ServerCapabilities.builder().tools(false).build())
            .tools(tools())
            .build();
    try {
      closed.await();
    } finally {
      server.closeGracefully();
    }
  }

  static List<SyncToolSpecification> tools() {
    McpSchema.Tool version =
        McpSchema.Tool.builder("odmkit_version", Map.of("type", "object", "properties", Map.of()))
            .title("odmkit version")
            .description("The running odmkit version. Use it to check the assistant is connected.")
            .annotations(new McpSchema.ToolAnnotations(null, true, false, true, false, null))
            .build();
    return List.of(
        SyncToolSpecification.builder()
            .tool(version)
            .callHandler(
                (exchange, request) ->
                    McpSchema.CallToolResult.builder()
                        .structuredContent(Map.of("version", Version.get()))
                        .addTextContent("odmkit " + Version.get())
                        .build())
            .build());
  }
}
