# --- Build stage ---
FROM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /app
COPY backend/pom.xml .
COPY backend/src ./src
RUN apk add --no-cache maven && mvn package -DskipTests -q

# --- Run stage ---
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

# Create non-root user for security
RUN addgroup -S repoinsight && adduser -S repoinsight -G repoinsight

# The analysis shells out to git (clone, fetch, worktree, rev-list)
RUN apk add --no-cache git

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