FROM maven:3.9-eclipse-temurin-21
# pg_dump and pg_restore of the same major version as the test database (BoxExportCheck). Before the sources, so that
# this layer stays cached.
RUN apt-get update && apt-get install -y --no-install-recommends curl ca-certificates gnupg \
    && curl -fsSL https://www.postgresql.org/media/keys/ACCC4CF8.asc | gpg --dearmor -o /usr/share/keyrings/pgdg.gpg \
    && echo "deb [signed-by=/usr/share/keyrings/pgdg.gpg] https://apt.postgresql.org/pub/repos/apt $(. /etc/os-release; echo $VERSION_CODENAME)-pgdg main" > /etc/apt/sources.list.d/pgdg.list \
    && apt-get update && apt-get install -y --no-install-recommends postgresql-client-17 \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /src
COPY . ./
ARG STAMP
RUN --mount=type=cache,target=/root/.m2 echo "$STAMP" && mvn -o -B -q package -DskipTests
RUN mkdir run && cd run && jar xf ../target/platform.jar BOOT-INF/lib
