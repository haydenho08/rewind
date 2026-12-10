# One container: the Java game server, which also serves the built browser client.
# Build:  docker build -t lagless .
# Run:    docker run -p 8080:8080 lagless      -> http://localhost:8080
#
# Three stages so the final image has only a JRE and the built files (no JDK, Node or sources).

# 1. Build the client (TypeScript -> client/dist).
FROM node:24-alpine AS client
WORKDIR /src/client
COPY client/package.json client/package-lock.json ./
RUN npm ci
COPY client/ ./
COPY shared/ /src/shared/
RUN npm run build

# 2. Build the server (and run nothing else: tests run in CI, not in the image build).
FROM eclipse-temurin:21-jdk AS server
WORKDIR /src
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle/ gradle/
RUN chmod +x gradlew && ./gradlew --version --no-daemon
COPY sim/ sim/
COPY server/ server/
COPY loadtest/build.gradle.kts loadtest/
RUN ./gradlew :server:installDist --no-daemon

# 3. Runtime: a small JRE image, running as a non-root user.
FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S lagless && adduser -S lagless -G lagless
WORKDIR /app
COPY --from=server /src/server/build/install/server/lib/ /app/lib/
COPY --from=client /src/client/dist/ /app/client/
ENV PORT=8080 \
    LAGLESS_STATIC_DIR=/app/client
USER lagless
EXPOSE 8080
# MaxRAMPercentage: size the heap from the container's memory limit (small hosts have 256-512 MB).
CMD ["java", "-XX:MaxRAMPercentage=75", "-cp", "/app/lib/*", "dev.lagless.server.Main"]
