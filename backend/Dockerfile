# --- Build stage ---
FROM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /app
COPY backend/pom.xml .
COPY backend/src ./src
RUN apk add --no-cache maven && mvn package -DskipTests -q

# --- Run stage ---
# Ubuntu, not Alpine: onnxruntime's native library needs glibc and libstdc++, which Alpine lacks
FROM eclipse-temurin:21-jre-noble
WORKDIR /app

# Create non-root user for security
RUN groupadd --system repoinsight && useradd --system --gid repoinsight --create-home repoinsight

# The analysis shells out to git (clone, fetch, worktree, rev-list)
RUN apt-get update \
    && apt-get install -y --no-install-recommends git ca-certificates libstdc++6 libgomp1 \
    && rm -rf /var/lib/apt/lists/*

COPY --from=build /app/target/backend-0.0.1-SNAPSHOT.jar app.jar
COPY config/weights.json /app/config/weights.json

# Clone cache and per-job work dirs (analysis.repos-dir / work-dir, relative to /app)
RUN mkdir -p /app/repos/_work && chown -R repoinsight:repoinsight /app
USER repoinsight

EXPOSE 8080

ENTRYPOINT ["java", \
  "-Xms512m", "-Xmx1536m", \
  "--enable-native-access=ALL-UNNAMED", \
  "-jar", "app.jar"]