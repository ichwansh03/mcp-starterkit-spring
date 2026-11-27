package mcp;

import com.google.adk.agents.BaseAgent;
import com.google.adk.agents.LlmAgent;
import com.google.adk.events.Event;
import com.google.adk.runner.InMemoryRunner;
import com.google.adk.sessions.Session;
import com.google.adk.tools.mcp.McpToolset;
import com.google.adk.tools.mcp.StdioServerParameters;
import com.google.adk.tools.mcp.StreamableHttpServerParameters;
import com.google.genai.types.Content;
import com.google.genai.types.Part;
import io.reactivex.rxjava3.core.Flowable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Travel planner agent backed by two MCP servers.
 *
 * <ul>
 *   <li>Filesystem (stdio): {@code npx -y @modelcontextprotocol/server-filesystem}, sandboxed to
 *       {@link #FS_ROOT}. Set {@code MCP_FS_ROOT} to choose that directory; otherwise {@code
 *       ~/mcp-files} is created and used.
 *   <li>Google Maps (streamable HTTP): {@code https://mapstools.googleapis.com/mcp}, authenticated
 *       with {@code GOOGLE_MAPS_API_KEY}.
 * </ul>
 *
 * <p>ADK web discovers agents through a public static {@code ROOT_AGENT} field: run {@code mvn -q
 * compile && ./run.sh} and pick {@code travel_planner}.
 */
public class TravelPlannerAgentCreator {

  private static final String APP_NAME = "travel_planner_app";
  private static final String USER_ID = "user_1";
  private static final String AGENT_NAME = "travel_planner";
  private static final String MODEL_NAME = "gemini-flash-latest";

  /** Sandbox directory exposed to the MCP server. Never point this at your home or repo root. */
  private static final Path FS_ROOT = resolveFsRoot();

  /**
   * Kept as fields so the CLI entry point can close the MCP clients and their child processes. The
   * web server keeps them open for the lifetime of the process.
   */
  private static final McpToolset FS_TOOLSET = createFilesystemToolset();

  private static final McpToolset MAPS_TOOLSET = createMapsToolset();

  /** Discovered by the ADK web server (CompiledAgentLoader). */
  public static final BaseAgent ROOT_AGENT = initAgent();

  private static Path resolveFsRoot() {
    String configured = System.getenv("MCP_FS_ROOT");
    Path root;
    if (configured == null || configured.isBlank()) {
      root = Path.of(System.getProperty("user.home"), "mcp-files");
      try {
        Files.createDirectories(root);
      } catch (IOException e) {
        throw new IllegalStateException("Cannot create default MCP root " + root, e);
      }
    } else {
      root = Path.of(configured).toAbsolutePath().normalize();
    }

    if (!Files.isDirectory(root)) {
      throw new IllegalStateException(
          "MCP_FS_ROOT must be an existing directory: " + root.toAbsolutePath());
    }
    return root.toAbsolutePath().normalize();
  }

  private static McpToolset createFilesystemToolset() {
    // The filesystem server only exposes paths under the directories passed as arguments.
    return new McpToolset(
        StdioServerParameters.builder()
            .command("npx")
            .args(List.of("-y", "@modelcontextprotocol/server-filesystem", FS_ROOT.toString()))
            .build()
            .toServerParameters());
  }

  private static McpToolset createMapsToolset() {
    String apiKey = System.getenv("GOOGLE_MAPS_API_KEY");
    if (apiKey == null || apiKey.isBlank()) {
      throw new IllegalStateException("Set GOOGLE_MAPS_API_KEY before starting the agent.");
    }

    return new McpToolset(
        StreamableHttpServerParameters.builder()
            .url("https://mapstools.googleapis.com/mcp")
            // The transport sets the Content-Type and Accept headers itself.
            .headers(Map.of("X-Goog-Api-Key", apiKey))
            .timeout(Duration.ofSeconds(5))
            .readTimeout(Duration.ofSeconds(300))
            .build());
  }

  public static BaseAgent initAgent() {
    return LlmAgent.builder()
        .name(AGENT_NAME)
        .description("Agent that plans travel routes and manages files under a sandboxed MCP root.")
        .model(MODEL_NAME)
        .instruction(
            "You are a travel planner. Use the Google Maps tools to plan routes and search"
                + " locations, and the filesystem tools to read and write notes inside the MCP root"
                + " directory. Never claim an operation succeeded unless a tool result confirms it,"
                + " and never try to escape the allowed directories.")
        .tools(FS_TOOLSET, MAPS_TOOLSET)
        .build();
  }

  public static void main(String[] args) {
    try {
      InMemoryRunner runner = new InMemoryRunner(ROOT_AGENT, APP_NAME);
      Session session = runner.sessionService().createSession(APP_NAME, USER_ID).blockingGet();

      Content userMessage =
          Content.fromParts(
              Part.fromText(
                  "List the allowed directories, then plan a walking route from Monas to"
                      + " Bundaran HI in Jakarta and save the summary to a file."));

      Flowable<Event> events = runner.runAsync(USER_ID, session.id(), userMessage);
      events.blockingForEach(
          event -> {
            if (event.finalResponse()) {
              System.out.println(event.stringifyContent());
            }
          });
    } finally {
      // Stops the stdio child process so the JVM can exit.
      closeQuietly(FS_TOOLSET);
      closeQuietly(MAPS_TOOLSET);
    }
  }

  private static void closeQuietly(McpToolset toolset) {
    try {
      toolset.close();
    } catch (Exception e) {
      System.err.println("Failed to close MCP toolset: " + e.getMessage());
    }
  }
}
