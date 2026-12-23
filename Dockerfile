# syntax=docker/dockerfile:1

# ---- Stage 1: build ----
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
COPY src ./src
# the shared contracts arrive from the "contracts" context that docker-compose provides
COPY --from=contracts /proto /contracts/proto
# the cache mount keeps downloaded libraries between builds, so only the first build is slow
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -DskipTests -Dcontracts.proto=/contracts/proto package

# ---- Stage 2: the small image we run ----
FROM eclipse-temurin:21-jre
RUN useradd -u 10001 app && mkdir /data && chown app /data
COPY --from=build /src/target/forge-chat-0.1.0.jar /app/chat.jar
USER app
WORKDIR /data
EXPOSE 8085
CMD ["java", "-jar", "/app/chat.jar"]