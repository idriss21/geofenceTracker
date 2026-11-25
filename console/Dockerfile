# syntax=docker/dockerfile:1.7

# Both stages default to linux/amd64 (the air-gapped host is x86_64), so the
# image is ALWAYS amd64 however it is built — even on an Apple Silicon laptop.
# The build stage platform is overridable via --build-arg BUILD_PLATFORM for
# native-speed npm/vite on an arm64 builder (the static dist/ output is
# arch-independent and copies cleanly into the amd64 runtime stage).

# ---- build stage (defaults to linux/amd64; override for native speed) ----
ARG BUILD_PLATFORM=linux/amd64
FROM --platform=$BUILD_PLATFORM node:20.14-alpine AS build
WORKDIR /app
# Copy manifests first for layer caching.
COPY package.json package-lock.json* ./
RUN npm ci --no-audit --no-fund
COPY . .
RUN npm run build

# ---- runtime stage: unprivileged static server, pinned to linux/amd64 ----
# nginx-unprivileged runs as a non-root user (uid 101) and listens on 8080.
FROM --platform=linux/amd64 nginxinc/nginx-unprivileged:1.27-alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html
# Container health check (curl is not present on alpine nginx; use wget).
USER 101
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=3s --start-period=5s --retries=3 \
  CMD wget -qO- http://127.0.0.1:8080/health >/dev/null || exit 1
