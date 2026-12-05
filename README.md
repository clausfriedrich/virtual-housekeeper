# virtual-housekeeper

A virtual housekeeper: an MCP server for Claude.

The server infrastructure (transports, bearer token, health check, container image, build
pipeline) follows [ccu-historian-mcp](https://github.com/clausfriedrich/ccu-historian-mcp).
The housekeeper logic itself is still to come.

## Tools

| Tool | Purpose |
|---|---|
| `get_version` | Name and version of the running server, plus the Java version |

New tools get their own class in the package `tools` and are registered in
`VirtualHousekeeperServer.configure`. Errors are returned as tool results with `isError`,
so that Claude sees the message.

Transports: STDIO (default, for Claude Desktop) and Streamable HTTP with a bearer token
(for running in a container, e.g. for Claude Code in the home network).
Protocol: the older generation of the MCP Java SDK 2.2.0 ("legacy", specification 2024-11-05 to 2025-11-25).

## Requirements

- Java 25 (JDK), Maven 3.9 or newer

## Build

```powershell
mvn clean verify
```

Result: `target/virtual-housekeeper-<version>-all.jar`, a JAR with all dependencies.

## Configuration

Environment variables only, so that no addresses or keys end up in the repository:

| Variable | Required | Meaning |
|---|---|---|
| `MCP_TRANSPORT` | no | `stdio` (default) or `http` |
| `MCP_PORT` | no | HTTP port, default `8765` |
| `MCP_BIND_ADDRESS` | no | Address the HTTP server listens on, default `0.0.0.0` (all interfaces) |
| `MCP_AUTH_TOKEN` | for `http` | Bearer token clients must send; at least 32 characters |

## Using it with Claude Desktop

Add an entry to `claude_desktop_config.json` (adjust paths). Claude Desktop writes to this
file itself; make a backup before editing and do not remove existing content.

```json
{
  "mcpServers": {
    "virtual-housekeeper": {
      "command": "C:\\Program Files\\Eclipse Adoptium\\jdk-25.0.3.9-hotspot\\bin\\java.exe",
      "args": [
        "-Djdk.net.unixdomain.tmpdir=C:\\Windows\\Temp",
        "-jar",
        "C:\\path\\to\\virtual-housekeeper-<version>-all.jar"
      ]
    }
  }
}
```

- Use the full path to Java 25; an older Java on the `PATH` fails with `UnsupportedClassVersionError`.
- Server messages (stderr) end up in the MCP log of Claude Desktop. stdout is reserved for the
  MCP protocol.
- Claude Desktop reads this file only at startup: restart it after changes.

## Running over HTTP

With `MCP_TRANSPORT=http` the server listens on `http://<host>:<MCP_PORT>`:

| Path | Token | Purpose |
|---|---|---|
| `/mcp` | required | MCP endpoint (Streamable HTTP) |
| `/health` | no | Returns `ok` while the server runs; for health checks, reveals no data |

- Clients must send `Authorization: Bearer <MCP_AUTH_TOKEN>`; otherwise the server answers 401.
- Requests carrying an `Origin` header are rejected with 403. MCP clients do not send one,
  browsers do, so web pages in the network cannot talk to the server.
- The token is never written to the log.

Generate a token (64 hex characters from a cryptographically secure random generator),
e.g. in PowerShell:

```powershell
$bytes = New-Object byte[] 32; [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes); -join ($bytes | ForEach-Object { '{0:x2}' -f $_ })
```

or on Linux/macOS: `openssl rand -hex 32`.

Start locally for a test:

```powershell
$env:MCP_TRANSPORT = "http"; $env:MCP_AUTH_TOKEN = "<token>"
java "-Djdk.net.unixdomain.tmpdir=C:\Windows\Temp" -jar target\virtual-housekeeper-<version>-all.jar
```

On Windows, Java internally uses a Unix domain socket in the temp directory (for NIO
selectors). On at least one machine this fails in the user temp directory with
`Unable to establish loopback connection`; `-Djdk.net.unixdomain.tmpdir` points it to another
folder. In the container (Linux) this is not needed.

### Running in a container

The `Dockerfile` builds the JAR with Maven (`maven:3.9-eclipse-temurin-25`, tests included)
and runs it on `eclipse-temurin:25-jre` in HTTP mode, as an unprivileged user. Nothing about
addresses or the token is part of the image; everything is passed at runtime:

```powershell
docker build --platform linux/amd64 -t virtual-housekeeper .
docker run -d --name virtual-housekeeper -p 8765:8765 -e MCP_AUTH_TOKEN=<token> virtual-housekeeper
```

- The image sets `MCP_TRANSPORT=http`, `MCP_PORT=8765` and `MCP_BIND_ADDRESS=0.0.0.0`.
- The build uses a BuildKit cache mount for the Maven repository (BuildKit is the default
  since Docker 23).
- Health check: the runtime image contains neither curl nor wget, so `HEALTHCHECK` runs the
  small class `HealthCheck` from the JAR, which calls `/health` inside the container.
- If a service the server talks to uses a certificate from your own CA, the base image can add
  it: mount it to `/certificates/<name>.crt` and set `USE_SYSTEM_CA_CERTS=1`
  (see the [eclipse-temurin image](https://hub.docker.com/_/eclipse-temurin)).

Released images are published as `ghcr.io/clausfriedrich/virtual-housekeeper:<version>`
(and `:latest`), see [Releases](#releases).

### Using it with Claude Code

```powershell
claude mcp add --transport http virtual-housekeeper http://<host>:8765/mcp --header "Authorization: Bearer <token>" --scope user
```

Alternatively in a `.mcp.json`, where `${VAR}` is expanded, so the token stays out of the file:

```json
{
  "mcpServers": {
    "virtual-housekeeper": {
      "type": "http",
      "url": "http://<host>:8765/mcp",
      "headers": { "Authorization": "Bearer ${VIRTUAL_HOUSEKEEPER_TOKEN}" }
    }
  }
}
```

Prefer the `user` or `local` scope; do not commit a `.mcp.json` with your home network
address to a public repository.

## Releases

The workflow `.github/workflows/build.yml` runs the tests and builds the container image for
every push to `main` and every pull request; the image is not published then.

Maven runs only in the test job. The image build and the release take the fat JAR it built:
the workflow replaces the Dockerfile's `jar` stage with that JAR (`build-contexts`), so the
Maven build stage is skipped in CI. Its cache mount would be empty on every runner, and the
repeated downloads from Maven Central can fail with HTTP 429 (Too Many Requests). A local
`docker build` still builds the JAR in the container.

A tag `v<version>` that matches the version in `pom.xml` creates a release:

1. Set the version in `pom.xml` to the release version (e.g. `0.1.0`, without `-SNAPSHOT`), commit.
2. `git tag -a v0.1.0 -m "Release 0.1.0"` and `git push origin main v0.1.0`.
3. The workflow pushes the image to `ghcr.io` (tags `0.1.0`, `0.1`, `latest`, `sha-<commit>`)
   and creates a GitHub release with `virtual-housekeeper-0.1.0-all.jar`.
4. Set the next development version (e.g. `0.2.0-SNAPSHOT`) and commit.

If the tag does not match the version in `pom.xml`, the workflow fails before anything is published.

## Structure

```
de.clausfriedrich.virtualhousekeeper
├── VirtualHousekeeperServer   startup, transport selection, tool registration
├── ServerConfig               MCP_TRANSPORT, MCP_PORT, MCP_BIND_ADDRESS, MCP_AUTH_TOKEN
├── http                       HTTP transport (embedded Jetty)
│   ├── HttpTransportServer    Jetty setup, /mcp and /health
│   ├── BearerTokenFilter      token check for /mcp
│   ├── HealthServlet          /health
│   └── HealthCheck            container health check, calls /health
└── tools                      thin MCP layer, one class per tool, ToolSupport for shared parts
    └── GetVersionTool         get_version
```

## License

MIT, see [LICENSE](LICENSE).
