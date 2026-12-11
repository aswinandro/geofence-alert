# syntax=docker/dockerfile:1.7
# Backend image. Built by deploy/bundle/build-bundle.sh for linux/amd64; nothing secret or
# environment-specific is baked in (users file, keys and passwords are mounted at start-up).

# Build stage runs on the build machine's own platform: the jar is platform independent.
FROM --platform=$BUILDPLATFORM maven:3.9.12-eclipse-temurin-21-alpine AS build
WORKDIR /src
COPY pom.xml .
RUN --mount=type=cache,target=/root/.m2 mvn -B -q dependency:go-offline
COPY src ./src
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -DskipTests package \
 && cp target/geofence-alert-backend.jar /app.jar \
 && java -Djarmode=tools -jar /app.jar extract --layers --launcher --destination /extracted

FROM eclipse-temurin:21.0.9_10-jre-alpine
RUN addgroup -S -g 10001 app && adduser -S -D -H -u 10001 -G app app
WORKDIR /app
# Dependencies first: they change rarely, so versions share these layers in the bundle.
COPY --from=build /extracted/dependencies/ ./
COPY --from=build /extracted/spring-boot-loader/ ./
COPY --from=build /extracted/snapshot-dependencies/ ./
COPY --from=build /extracted/application/ ./
USER 10001:10001
ENV SERVER_PORT=8080 \
    MANAGEMENT_PORT=9090 \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=70 -XX:+ExitOnOutOfMemoryError -Duser.timezone=UTC"
EXPOSE 8080 9090
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
