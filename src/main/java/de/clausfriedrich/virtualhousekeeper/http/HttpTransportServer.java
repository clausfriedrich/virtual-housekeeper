package de.clausfriedrich.virtualhousekeeper.http;

import java.util.EnumSet;
import java.util.function.Function;

import org.eclipse.jetty.ee11.servlet.FilterHolder;
import org.eclipse.jetty.ee11.servlet.ServletContextHandler;
import org.eclipse.jetty.ee11.servlet.ServletHolder;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.DefaultServerTransportSecurityValidator;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import jakarta.servlet.DispatcherType;

/**
 * MCP over HTTP ("Streamable HTTP" transport of the SDK), served by an embedded Jetty.
 * <ul>
 * <li>{@code /mcp}: the MCP endpoint, protected by {@link BearerTokenFilter}</li>
 * <li>{@code /health}: liveness check without token, see {@link HealthServlet}</li>
 * </ul>
 * Requests with an {@code Origin} header are rejected (403): MCP clients such as
 * Claude Code do not send one, browsers do. This blocks web pages in the home
 * network from talking to the server.
 */
public final class HttpTransportServer implements AutoCloseable {

	public static final String MCP_ENDPOINT = "/mcp";

	public static final String HEALTH_ENDPOINT = "/health";

	private static final Logger log = LoggerFactory.getLogger(HttpTransportServer.class);

	private final Server jetty;

	private final ServerConnector connector;

	private final McpSyncServer mcpServer;

	private HttpTransportServer(Server jetty, ServerConnector connector, McpSyncServer mcpServer) {
		this.jetty = jetty;
		this.connector = connector;
		this.mcpServer = mcpServer;
	}

	/**
	 * Creates the MCP server on the HTTP transport and starts Jetty.
	 *
	 * @param bindAddress address to listen on, e.g. {@code 0.0.0.0}
	 * @param port        port to listen on; 0 picks a free port (for tests)
	 * @param token       bearer token that clients must send
	 * @param jsonMapper  JSON mapper of the SDK
	 * @param mcpBuilder  finishes the MCP server: server info, tools, ... and {@code build()}
	 * @throws Exception if Jetty cannot start, e.g. because the port is in use
	 */
	public static HttpTransportServer start(String bindAddress, int port, String token, McpJsonMapper jsonMapper,
			Function<McpServer.StreamableSyncSpecification, McpSyncServer> mcpBuilder) throws Exception {
		return start(bindAddress, port, token, null, jsonMapper, mcpBuilder);
	}

	/**
	 * As above, with a lockout of addresses after wrong tokens.
	 *
	 * @param lockout locks addresses after wrong tokens, {@code null} for none
	 */
	public static HttpTransportServer start(String bindAddress, int port, String token, TokenLockout lockout,
			McpJsonMapper jsonMapper, Function<McpServer.StreamableSyncSpecification, McpSyncServer> mcpBuilder)
			throws Exception {
		HttpServletStreamableServerTransportProvider transport = HttpServletStreamableServerTransportProvider
			.builder()
			.jsonMapper(jsonMapper)
			.mcpEndpoint(MCP_ENDPOINT)
			// No allowed origins configured: any request that carries an Origin header is rejected.
			.securityValidator(DefaultServerTransportSecurityValidator.builder().build())
			.build();
		McpSyncServer mcpServer = mcpBuilder.apply(McpServer.sync(transport));

		Server jetty = new Server();
		ServerConnector connector = new ServerConnector(jetty);
		connector.setHost(bindAddress);
		connector.setPort(port);
		jetty.addConnector(connector);

		ServletContextHandler context = new ServletContextHandler();
		context.setContextPath("/");

		ServletHolder mcpHolder = new ServletHolder(transport);
		mcpHolder.setAsyncSupported(true); // the SDK answers asynchronously (server-sent events)
		context.addServlet(mcpHolder, MCP_ENDPOINT);

		FilterHolder tokenFilter = new FilterHolder(new BearerTokenFilter(token, lockout));
		tokenFilter.setAsyncSupported(true);
		context.addFilter(tokenFilter, MCP_ENDPOINT, EnumSet.of(DispatcherType.REQUEST));

		context.addServlet(new ServletHolder(new HealthServlet()), HEALTH_ENDPOINT);

		jetty.setHandler(context);
		try {
			jetty.start();
		}
		catch (Exception e) {
			mcpServer.closeGracefully();
			jetty.stop();
			throw e;
		}
		log.info("Listening on http://{}:{}{}", bindAddress, connector.getLocalPort(), MCP_ENDPOINT);
		return new HttpTransportServer(jetty, connector, mcpServer);
	}

	/** The port actually used (relevant when started with port 0). */
	public int port() {
		return connector.getLocalPort();
	}

	@Override
	public void close() throws Exception {
		mcpServer.closeGracefully();
		jetty.stop();
	}

}
