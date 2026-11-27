FROM maven:3.9-eclipse-temurin-21
WORKDIR /src
COPY . ./
ARG STAMP
RUN --mount=type=cache,target=/root/.m2 echo "$STAMP" && mvn -o -B -q package -DskipTests
RUN mkdir run && cd run && jar xf ../target/platform.jar BOOT-INF/lib
