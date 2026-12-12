package de.clausfriedrich.virtualhousekeeper;

import java.time.Clock;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.admin.AdminConfig;
import de.clausfriedrich.virtualhousekeeper.admin.AdminServer;
import de.clausfriedrich.virtualhousekeeper.http.HttpTransportServer;
import de.clausfriedrich.virtualhousekeeper.tools.GetVersionTool;
import de.clausfriedrich.virtualhousekeeper.tools.VariableTools;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.Variables;
import de.clausfriedrich.virtualhousekeeper.webhook.WebhookConfig;
import de.clausfriedrich.virtualhousekeeper.webhook.WebhookServer;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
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
 * when {@code ADMIN_PASSWORD} is set (see {@link AdminConfig}, {@link AdminServer}), and the webhook
 * endpoint for camera events when {@code REOLINK_WEBHOOK_PORT} is set (see {@link WebhookConfig},
 * {@link WebhookServer}).
 * Protocol: "legacy" generation of the SDK (specification up to 2025-11-25).
 */
public final class VirtualHousekeeperServer {

	private static final Logger log = LoggerFactory.getLogger(VirtualHousekeeperServer.class);

	static final String SERVER_NAME = "virtual-housekeeper";

	private static final String INSTRUCTIONS = """
			Virtual housekeeper. \
			'get_version' returns the name and version of the running server. \
			'list_variables' and 'get_variable' show the housekeeper's variables, 'set_variable' changes one \
			(only where the admin allowed it). The variable tools work only while the admin has switched on \
			MCP access in the admin interface.""";

	private VirtualHousekeeperServer() {
	}

	public static void main(String[] args) {
		ServerConfig serverConfig;
		AdminConfig adminConfig;
		WebhookConfig webhookConfig;
		try {
			serverConfig = ServerConfig.fromEnvironment(System.getenv());
			adminConfig = AdminConfig.fromEnvironment(System.getenv());
			webhookConfig = WebhookConfig.fromEnvironment(System.getenv(), adminConfig.dataDir());
		}
		catch (IllegalArgumentException e) {
			log.error("Configuration error: {}", e.getMessage());
			System.exit(1);
			return;
		}

		VariableRegistry registry;
		try {
			registry = VariableRegistry.open(adminConfig.dataDir(), Variables.builtIn(), Clock.systemUTC());
		}
		catch (RuntimeException e) {
			log.error("Cannot load the configuration from {}: {}", adminConfig.dataDir(), e.getMessage());
			System.exit(1);
			return;
		}

		McpJsonMapper jsonMapper = McpJsonDefaults.getMapper();

		switch (serverConfig.transport()) {
			case STDIO -> {
				McpSyncServer server = configure(McpServer.sync(new StdioServerTransportProvider(jsonMapper)),
						jsonMapper, registry)
					.build();
				Runtime.getRuntime().addShutdownHook(new Thread(server::closeGracefully, "mcp-shutdown"));
				// No need to wait here: the STDIO transport keeps the process alive with its own
				// threads until stdin is closed.
			}
			case HTTP -> {
				HttpTransportServer server;
				try {
					server = HttpTransportServer.start(serverConfig.bindAddress(), serverConfig.port(),
							serverConfig.authToken(), jsonMapper, spec -> configure(spec, jsonMapper, registry).build());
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
		startAdminInterface(adminConfig, registry);
		startWebhookEndpoint(webhookConfig);
		log.info("{} {} started, {}, {}, {}", SERVER_NAME, version(), serverConfig, adminConfig, webhookConfig);
	}

	/** Starts the webhook endpoint for camera events if a port is configured; exits if that fails. */
	private static void startWebhookEndpoint(WebhookConfig webhookConfig) {
		if (!webhookConfig.enabled()) {
			log.info("Webhook endpoint disabled: {} is not set.", WebhookConfig.ENV_PORT);
			return;
		}
		WebhookServer webhook;
		try {
			webhook = WebhookServer.start(webhookConfig, Clock.systemUTC(), ZoneId.systemDefault());
		}
		catch (Exception e) {
			log.error("Could not start the webhook endpoint: {}", e.getMessage());
			System.exit(1);
			return;
		}
		Runtime.getRuntime().addShutdownHook(new Thread(() -> {
			try {
				webhook.close();
			}
			catch (Exception e) {
				log.warn("Error while stopping the webhook endpoint: {}", e.getMessage());
			}
		}, "webhook-shutdown"));
	}

	/** Starts the admin web interface if a password is configured; exits if that fails. */
	private static void startAdminInterface(AdminConfig adminConfig, VariableRegistry registry) {
		if (!adminConfig.enabled()) {
			log.info("Admin interface disabled: {} is not set.", AdminConfig.ENV_PASSWORD);
			return;
		}
		AdminServer admin;
		try {
			admin = AdminServer.start(adminConfig, SERVER_NAME, version(), registry);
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
	public static <S extends McpServer.SyncSpecification<S>> S configure(S spec, McpJsonMapper jsonMapper,
			VariableRegistry registry) {
		// The SDK's builder methods return the general type SyncSpecification<S>, not S.
		// They modify the builder itself, so we call them one by one and return the original object.
		spec.serverInfo(SERVER_NAME, version());
		spec.instructions(INSTRUCTIONS);
		spec.capabilities(ServerCapabilities.builder().tools(false).build());
		// New housekeeper tools are added to this list.
		List<SyncToolSpecification> tools = new ArrayList<>();
		tools.add(new GetVersionTool(SERVER_NAME, version(), jsonMapper).specification());
		tools.addAll(new VariableTools(registry, jsonMapper).specifications());
		spec.tools(tools);
		return spec;
	}

	/** Version from the JAR manifest; there is none when started from the IDE. */
	static String version() {
		String version = VirtualHousekeeperServer.class.getPackage().getImplementationVersion();
		return version == null ? "dev" : version;
	}

}
