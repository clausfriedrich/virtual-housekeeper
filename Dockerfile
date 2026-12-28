# syntax=docker/dockerfile:1

# Container image of virtual-housekeeper in HTTP mode (Streamable HTTP with bearer token).
# Build:  docker build --platform linux/amd64 -t virtual-housekeeper .
# All configuration comes from environment variables at runtime, see README.md.
# No addresses, keys or the token are baked into the image.

# --- Build stage: Maven with JDK 25 ----------------------------------------------------------
FROM maven:3.9-eclipse-temurin-25 AS build
WORKDIR /src

COPY pom.xml .
COPY src ./src
COPY docs ./docs

# The cache mount keeps the local Maven repository between builds (needs BuildKit).
# "package" also runs the tests.
RUN --mount=type=cache,target=/root/.m2 \
    mvn --batch-mode --no-transfer-progress package \
 && cp target/virtual-housekeeper-*-all.jar /virtual-housekeeper.jar

# --- JAR stage: the fat JAR that goes into the image -----------------------------------------
# Locally this is simply the JAR from the build stage. The GitHub Actions workflow replaces this
# stage with the JAR its test job already built ("build-contexts: jar=..." of
# docker/build-push-action, a directory containing virtual-housekeeper.jar). BuildKit then skips
# the build stage: no second download from Maven Central and no second test run.
FROM build AS jar

# --- Runtime stage: JRE 25 only --------------------------------------------------------------
FROM eclipse-temurin:25-jre

LABEL org.opencontainers.image.title="virtual-housekeeper" \
      org.opencontainers.image.description="MCP server for a virtual housekeeper" \
      org.opencontainers.image.source="https://github.com/clausfriedrich/virtual-housekeeper" \
      org.opencontainers.image.licenses="MIT"

# Security updates of the Ubuntu packages published since the base image was built: the base
# image is rebuilt only now and then, so each image of ours gets them here. The package lists
# are removed again and do not stay in the image. The CI passes a new value of PACKAGE_UPGRADE
# for every run, so that a cached layer of an earlier build does not hide newer updates.
# /usr/bin/pebble (Canonical's service manager, a Go program of the Ubuntu base) is not used here,
# neither by our command nor by the base image's entrypoint; removed so that it brings no
# vulnerabilities of its own (Trivy reported HIGH ones in its Go standard library).
ARG PACKAGE_UPGRADE=local
RUN echo "Package upgrade ${PACKAGE_UPGRADE}" \
 && apt-get update \
 && DEBIAN_FRONTEND=noninteractive apt-get upgrade --yes --no-install-recommends \
 && rm -rf /var/lib/apt/lists/* \
 && rm -f /usr/bin/pebble

# Unprivileged system user without a login shell. It writes only to /data (configuration, TLS
# certificate, log files in /data/logs); everything else is read-only for it.
RUN useradd --system --uid 10001 --no-create-home --shell /usr/sbin/nologin mcp \
 && mkdir /data \
 && chown mcp /data

WORKDIR /app
COPY --from=jar /virtual-housekeeper.jar /app/virtual-housekeeper.jar

# The native library of SQLite (news archive). Otherwise it would be unpacked to /tmp at every start,
# where Docker does not allow executable files (tmpfs is mounted noexec by default).
RUN java -cp /app/virtual-housekeeper.jar de.clausfriedrich.virtualhousekeeper.news.SqliteLibrary /app/sqlite

# MCP endpoint on 8766. Admin interface (starts only with ADMIN_PASSWORD) on 8080 (HTTP, redirects
# only) and 8443 (HTTPS): an unprivileged user cannot always bind 80/443, so map them with
# "-p 80:8080 -p 443:8443". ADMIN_PUBLIC_HTTPS_PORT is the port the redirect sends browsers to.
# SQLITE_TMPDIR: compacting the news archive needs a temporary copy, too large for /tmp in memory.
ENV MCP_TRANSPORT=http \
    MCP_PORT=8766 \
    MCP_BIND_ADDRESS=0.0.0.0 \
    ADMIN_HTTP_PORT=8080 \
    ADMIN_HTTPS_PORT=8443 \
    ADMIN_PUBLIC_HTTPS_PORT=443 \
    DATA_DIR=/data \
    SQLITE_TMPDIR=/data

USER mcp
# Camera webhook (plain HTTP, home network only) on 8768, only when REOLINK_WEBHOOK_PORT is set.
EXPOSE 8766 8080 8443 8768
VOLUME /data

# The image contains neither curl nor wget; the check runs as a small Java class from the JAR.
# SerialGC and C1 only keep this short-lived JVM small and fast.
HEALTHCHECK --interval=30s --timeout=10s --start-period=30s --retries=3 \
    CMD ["java", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-cp", "/app/virtual-housekeeper.jar", \
         "de.clausfriedrich.virtualhousekeeper.http.HealthCheck"]

# The base image's ENTRYPOINT (/__cacert_entrypoint.sh) stays in place and runs this command.
CMD ["java", "-Dorg.sqlite.lib.path=/app/sqlite", "-jar", "/app/virtual-housekeeper.jar"]
