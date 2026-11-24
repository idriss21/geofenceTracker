# syntax=docker/dockerfile:1.7
#
# Multi-stage build for geofence-backend. Build tools (Gradle, JDK) live only
# in the build stage; the runtime image is a JRE-only Alpine image with a
# non-root user and wget (busybox) for the container healthcheck.
#
# Build for the target arch (the air-gapped host is x86_64):
#   docker buildx build --platform linux/amd64 -t geofence-backend:1.1.0 backend/

# ---- build stage ----
FROM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /build
# Copy the Gradle wrapper and manifests first for layer caching.
COPY gradle/ ./gradle/
COPY gradlew build.gradle settings.gradle ./
RUN chmod +x gradlew
# Pre-fetch dependencies (cache layer).
RUN ./gradlew --no-daemon dependencies || true
# Copy sources and zones reference data shipped with the image.
COPY src/ ./src/
RUN ./gradlew --no-daemon bootJar -x test

# ---- runtime stage: JRE-only, non-root ----
FROM eclipse-temurin:21-jre-alpine
# wget is present via busybox in alpine (used by the Compose healthcheck).
RUN addgroup -S app && adduser -S app -G app -h /app
WORKDIR /app
COPY --from=build /build/build/libs/*.jar app.jar
USER app
EXPOSE 8080
# Heap is sized at runtime via JAVA_OPTS (see deploy/compose.yml). 66% of a
# 768 MB limit is ~512 MB; the compose override pins -Xmx512m explicitly.
ENV JAVA_OPTS="-XX:MaxRAMPercentage=66 -XX:+UseG1GC"
# Resolve DB_PASSWORD from the mounted secret file (DB_PASSWORD_FILE) when the
# app didn't receive DB_PASSWORD directly. Keeps secrets off the command line
# and out of the image; the Spring datasource reads ${DB_PASSWORD} (see
# application.yml). JWT_SECRET_FILE and USERS_FILE are read by the app directly.
HEALTHCHECK --interval=10s --timeout=3s --start-period=25s --retries=6 \
  CMD wget -qO- http://127.0.0.1:8080/health >/dev/null 2>&1 || exit 1
ENTRYPOINT ["sh","-c","if [ -n \"$DB_PASSWORD_FILE\" ] && [ -z \"$DB_PASSWORD\" ]; then export DB_PASSWORD=\"$(cat \"$DB_PASSWORD_FILE\")\"; fi; exec java $JAVA_OPTS -jar app.jar"]
