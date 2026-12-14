# Multi-stage build: Maven (JDK 21) -> slim JRE 21 runtime.
#
# NOTE (build networking): on the dev machine container DNS only works with host
# networking, so docker-compose.yml builds this image with `network: host`
# (Maven must download dependencies). Plain `docker build` needs `--network host` too
# on such machines. Fallback if Maven still cannot resolve: run
# `scripts/mvn.sh -DskipTests package` on the host and replace the build stage by
# `COPY target/visitor-tracker.jar /app/visitor-tracker.jar`.

FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
# Dependency layer: cached by Docker's layer cache, re-resolved only when pom.xml changes.
# (No BuildKit/buildx on the dev machine, so no `RUN --mount=type=cache`.)
RUN mvn -B -q -DskipTests dependency:go-offline || true
COPY src ./src
RUN mvn -B -q -DskipTests package \
    && cp target/visitor-tracker.jar /visitor-tracker.jar

FROM eclipse-temurin:21-jre
RUN groupadd --system --gid 10001 app \
    && useradd --system --uid 10001 --gid app --home-dir /app --shell /usr/sbin/nologin app \
    && mkdir -p /app /data/photos \
    && chown -R app:app /app /data
WORKDIR /app
COPY --from=build --chown=app:app /visitor-tracker.jar /app/visitor-tracker.jar
USER app
ENV APP_PHOTO_DIR=/data/photos \
    JAVA_OPTS=""
# Photos live on a volume; ImageIO (JPEG/PNG/WebP) must work without a display.
VOLUME /data/photos
EXPOSE 8080
HEALTHCHECK --interval=15s --timeout=5s --start-period=60s --retries=10 \
  CMD curl -fsS http://localhost:${SERVER_PORT:-8080}/actuator/health || exit 1
ENTRYPOINT ["sh", "-c", "exec java -Djava.awt.headless=true -XX:MaxRAMPercentage=75 $JAVA_OPTS -jar /app/visitor-tracker.jar"]
