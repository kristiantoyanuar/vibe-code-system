FROM node:24-slim AS frontend
WORKDIR /src
# Carbon packages report usage to IBM from an install script: .npmrc stops install scripts.
ENV IBM_TELEMETRY_DISABLED=true
COPY frontend/package.json frontend/package-lock.json frontend/.npmrc ./
RUN npm ci --no-audit --no-fund
COPY frontend/ ./
RUN npm run build

FROM node:24-slim AS admin
WORKDIR /src
ENV IBM_TELEMETRY_DISABLED=true
COPY admin-frontend/package.json admin-frontend/package-lock.json admin-frontend/.npmrc ./
RUN npm ci --no-audit --no-fund
COPY admin-frontend/ ./
RUN npm run build

FROM node:24-bookworm-slim AS screen-builder
WORKDIR /src
COPY screen-builder/package.json screen-builder/package-lock.json ./
RUN npm ci --ignore-scripts --no-audit --no-fund
COPY screen-builder/build.mjs ./

# The whole JDK, for its compiler, without the parts nothing here uses. A stage of its own, so that changing code
# does not make a new copy of it.
FROM maven:3.9-eclipse-temurin-21 AS jdk
RUN cp -a /opt/java/openjdk /jdk && rm -rf /jdk/jmods /jdk/lib/src.zip /jdk/man

FROM maven:3.9-eclipse-temurin-21 AS backend
WORKDIR /src
COPY backend/ ./
RUN --mount=type=cache,target=/root/.m2 mvn -B -q package -DskipTests
# Libraries as separate files, so that the compiler can read them when a service is compiled.
RUN java -Djarmode=tools -jar target/platform.jar extract --destination /out

# The MCP server, in Rust. The same Debian release as the box's base image, and the Rust version of native-install.sh.
FROM rust:1.92-trixie AS mcp
WORKDIR /src
COPY mcp-server-rs/ ./
RUN --mount=type=cache,target=/usr/local/cargo/registry --mount=type=cache,target=/target \
    CARGO_TARGET_DIR=/target cargo build --release --locked && cp /target/release/mcp-server /mcp-server

# The box itself. Two images are made from it (docs/screens-design.md, step 5b): "box", the normal one and the last
# stage, so that a build with no target gives it; and "box-browser", the same plus the browser add-on. A build of "box"
# does not run the stages of the add-on.
FROM postgres:17 AS core
RUN apt-get update && apt-get install -y --no-install-recommends nginx git openssl openssh-client && rm -rf /var/lib/apt/lists/*
# The Git copy of what is built. A new volume here takes this owner.
RUN mkdir /var/lib/code && chown nobody:nogroup /var/lib/code
COPY --from=jdk /jdk /opt/java
ENV PATH="/opt/java/bin:${PATH}" \
    POSTGRES_DB=platform \
    POSTGRES_USER=platform \
    POSTGRES_HOST_AUTH_METHOD=trust
COPY --from=backend /out /opt/platform/app
COPY --from=mcp /mcp-server /opt/platform/mcp-server
COPY --from=frontend /src/dist /srv/frontend
COPY --from=admin /src/dist /srv/admin
COPY --from=screen-builder /usr/local/bin/node /usr/local/bin/node
COPY --from=screen-builder /usr/local/lib/node_modules/npm /usr/local/lib/node_modules/npm
COPY --from=screen-builder /src /opt/platform/screen-builder
RUN ln -s ../lib/node_modules/npm/bin/npm-cli.js /usr/local/bin/npm
COPY box/nginx.conf /etc/nginx/conf.d/default.conf
RUN rm -f /etc/nginx/sites-enabled/default
COPY box/start.sh /usr/local/bin/start-box
COPY box/mcp-nginx.sh /usr/local/bin/mcp-nginx.sh
COPY box/mcp-oauth-key.sh /usr/local/bin/mcp-oauth-key.sh
EXPOSE 80
STOPSIGNAL SIGTERM
HEALTHCHECK --interval=5s --timeout=3s --retries=24 CMD bash -c 'exec 3<>/dev/tcp/127.0.0.1/80 && printf "GET /api/health HTTP/1.0\r\n\r\n" >&3 && grep -q "\"engine\":\"UP\"" <&3'
ENTRYPOINT []
CMD ["start-box"]

# The runner's one library, without a browser: playwright-core drives the Chromium of the distribution.
FROM node:24-slim AS runner
WORKDIR /src
COPY screen-runner/package.json screen-runner/package-lock.json screen-runner/.npmrc ./
RUN npm ci --omit=dev --no-audit --no-fund

# The browser add-on: Chromium and Node from Debian (the packages a native install uses), fonts so that text is not
# boxes, and the runner. Started in place of the box: compose.yaml, profile "browser".
FROM core AS box-browser
RUN apt-get update \
    && apt-get install -y --no-install-recommends chromium fonts-liberation fonts-noto-core \
    && rm -rf /var/lib/apt/lists/*
COPY --from=runner /src/node_modules /opt/screen-runner/node_modules
COPY screen-runner/package.json screen-runner/runner.mjs /opt/screen-runner/
COPY box/start-browser.sh /usr/local/bin/start-box-browser
# The main app finds the runner here; the runner opens the box through nginx, which listens on 80 inside.
ENV BROWSER_URL=http://127.0.0.1:8090 \
    RUNNER_SITE=http://127.0.0.1:80 \
    CHROMIUM_PATH=/usr/bin/chromium \
    HOME=/tmp
CMD ["start-box-browser"]

# Last, so that it is what a build with no target makes: the normal box, exactly as "core".
FROM core AS box
