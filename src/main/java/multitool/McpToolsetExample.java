package multitool;

import com.google.adk.agents.BaseAgent;
import com.google.adk.agents.LlmAgent;
import com.google.adk.events.Event;
import com.google.adk.runner.InMemoryRunner;
import com.google.adk.sessions.Session;
import com.google.adk.tools.mcp.McpToolset;
import com.google.adk.tools.mcp.StdioServerParameters;
import com.google.genai.types.Content;
import com.google.genai.types.Part;
import io.reactivex.rxjava3.core.Flowable;
import java.util.List;

/**
 * MCP toolset example.
 *
 * <p>Connects to the official MCP "everything" server over stdio. Every tool exposed by that server
 * (echo, add, longTask, ...) becomes available to the agent without writing any Java tool code.
 *
 * <p>Run in the terminal:
 *
 * <pre>
 * mvn -q compile
 * java -cp "target/classes:$(cat target/classpath.txt)" multitool.McpToolsetExample
 * </pre>
 *
 * <p>Run in the ADK web UI: {@code ./run.sh}, then open http://localhost:8080 and pick
 * "mcp_everything_agent".
 */
public class McpToolsetExample {

  private static final String APP_NAME = "mcp_everything_app";
  private static final String USER_ID = "user_1";
  private static final String AGENT_NAME = "mcp_everything_agent";
  private static final String MODEL_NAME = "gemini-3-flash-preview";

  /**
   * Kept as a field so the CLI entry point can close the MCP client and its child process.
   * The web server keeps it open for the lifetime of the process.
   */
  private static final McpToolset MCP_TOOLSET = createToolset();

  /**
   * The ADK web server discovers agents by a public static ROOT_AGENT field, so keep this
   * available when starting the dev UI.
   */
  public static final BaseAgent ROOT_AGENT = initAgent();

  private static McpToolset createToolset() {
    // Starts `npx -y @modelcontextprotocol/server-everything` over stdio.
    // The first run may download the package, so give the process a few seconds.
    return new McpToolset(
        StdioServerParameters.builder()
            .command("npx")
            .args(List.of("-y", "@modelcontextprotocol/server-everything"))
            .build()
            .toServerParameters());
  }

  public static BaseAgent initAgent() {
    return LlmAgent.builder()
        .name(AGENT_NAME)
        .description("Agent that exposes tools from an MCP server.")
        .model(MODEL_NAME)
        .instruction(
            "You are a helpful assistant. Use the tools provided by the MCP server when they"
                + " fit the request. For arithmetic, prefer the MCP 'get-sum' tool (arguments a"
                + " and b). For repeating text, use the MCP 'echo' tool.")
        .tools(MCP_TOOLSET)
        .build();
  }

  public static void main(String[] args) {
    try {
      InMemoryRunner runner = new InMemoryRunner(ROOT_AGENT, APP_NAME);
      Session session = runner.sessionService().createSession(APP_NAME, USER_ID).blockingGet();

      Content userMessage =
          Content.fromParts(
              Part.fromText(
                  "Use the MCP get-sum tool to calculate 19 + 23, then use the MCP echo tool to"
                      + " echo 'MCP works'."));

      Flowable<Event> events = runner.runAsync(USER_ID, session.id(), userMessage);
      events.blockingForEach(
          event -> {
            if (event.finalResponse()) {
              System.out.println(event.stringifyContent());
            }
          });
    } finally {
      // Closes the MCP client connection and stops the stdio child process, so the JVM exits.
      MCP_TOOLSET.close();
    }
  }
}
