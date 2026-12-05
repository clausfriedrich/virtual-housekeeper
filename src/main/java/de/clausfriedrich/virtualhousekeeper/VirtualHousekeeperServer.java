package de.clausfriedrich.virtualhousekeeper;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.admin.AdminConfig;
import de.clausfriedrich.virtualhousekeeper.admin.AdminServer;
import de.clausfriedrich.virtualhousekeeper.http.HttpTransportServer;
import de.clausfriedrich.virtualhousekeeper.tools.GetVersionTool;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema.ServerCapabilities;

/**
 * Entry point. The transport is chosen with {@code MCP_TRANSPORT} (see {@link ServerConfig}):
 * <ul>
 * <li>{@code stdio} (default): stdin/stdout, the way Claude Desktop starts the server.
 * stdout then belongs to the MCP protocol alone; all messages go through SLF4J to stderr
 * (see {@code simplelogger.properties}). Never use {@code System.out.println}!</li>
 * <li>{@code http}: Streamable HTTP with bearer token, for the container
 * (see {@link HttpTransportServer}).</li>
 * </ul>
 * Independent of the transport, the admin web interface for configuring the housekeeper starts
 * when {@code ADMIN_PASSWORD} is set (see {@link AdminConfig}, {@link AdminServer}).
 * Protocol: "legacy" generation of the SDK (specification up to 2025-11-25).
 */
public final class VirtualHousekeeperServer {

	private static final Logger log = LoggerFactory.getLogger(VirtualHousekeeperServer.class);

	static final String SERVER_NAME = "virtual-housekeeper";

	private static final String INSTRUCTIONS = """
			Virtual housekeeper. \
			'get_version' returns the name and version of the running server.""";

	private VirtualHousekeeperServer() {
	}

	public static void main(String[] args) {
		ServerConfig serverConfig;
		AdminConfig adminConfig;
		try {
			serverConfig = ServerConfig.fromEnvironment(System.getenv());
			adminConfig = AdminConfig.fromEnvironment(System.getenv());
		}
		catch (IllegalArgumentException e) {
			log.error("Configuration error: {}", e.getMessage());
			System.exit(1);
			return;
		}

		McpJsonMapper jsonMapper = McpJsonDefaults.getMapper();

		switch (serverConfig.transport()) {
			case STDIO -> {
				McpSyncServer server = configure(McpServer.sync(new StdioServerTransportProvider(jsonMapper)),
						jsonMapper)
					.build();
				Runtime.getRuntime().addShutdownHook(new Thread(server::closeGracefully, "mcp-shutdown"));
				// No need to wait here: the STDIO transport keeps the process alive with its own
				// threads until stdin is closed.
			}
			case HTTP -> {
				HttpTransportServer server;
				try {
					server = HttpTransportServer.start(serverConfig.bindAddress(), serverConfig.port(),
							serverConfig.authToken(), jsonMapper, spec -> configure(spec, jsonMapper).build());
				}
				catch (Exception e) {
					log.error("Could not start the HTTP server: {}", e.getMessage());
					System.exit(1);
					return;
				}
				Runtime.getRuntime().addShutdownHook(new Thread(() -> {
					try {
						server.close();
					}
					catch (Exception e) {
						log.warn("Error while stopping the HTTP server: {}", e.getMessage());
					}
				}, "mcp-shutdown"));
				// Jetty's threads keep the process alive until it is stopped.
			}
		}
		startAdminInterface(adminConfig);
		log.info("{} {} started, {}, {}", SERVER_NAME, version(), serverConfig, adminConfig);
	}

	/** Starts the admin web interface if a password is configured; exits if that fails. */
	private static void startAdminInterface(AdminConfig adminConfig) {
		if (!adminConfig.enabled()) {
			log.info("Admin interface disabled: {} is not set.", AdminConfig.ENV_PASSWORD);
			return;
		}
		AdminServer admin;
		try {
			admin = AdminServer.start(adminConfig, SERVER_NAME, version());
		}
		catch (Exception e) {
			log.error("Could not start the admin interface: {}", e.getMessage());
			System.exit(1);
			return;
		}
		Runtime.getRuntime().addShutdownHook(new Thread(() -> {
			try {
				admin.close();
			}
			catch (Exception e) {
				log.warn("Error while stopping the admin interface: {}", e.getMessage());
			}
		}, "admin-shutdown"));
	}

	/**
	 * Sets server info, instructions, capabilities and tools. Shared by both transports
	 * (and by the tests), so that STDIO and HTTP offer exactly the same.
	 */
	public static <S extends McpServer.SyncSpecification<S>> S configure(S spec, McpJsonMapper jsonMapper) {
		// The SDK's builder methods return the general type SyncSpecification<S>, not S.
		// They modify the builder itself, so we call them one by one and return the original object.
		spec.serverInfo(SERVER_NAME, version());
		spec.instructions(INSTRUCTIONS);
		spec.capabilities(ServerCapabilities.builder().tools(false).build());
		// New housekeeper tools are added to this list.
		spec.tools(new GetVersionTool(SERVER_NAME, version(), jsonMapper).specification());
		return spec;
	}

	/** Version from the JAR manifest; there is none when started from the IDE. */
	static String version() {
		String version = VirtualHousekeeperServer.class.getPackage().getImplementationVersion();
		return version == null ? "dev" : version;
	}

}
