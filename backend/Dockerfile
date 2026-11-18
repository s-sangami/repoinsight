# --- Build stage ---
FROM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /app
COPY pom.xml .
COPY src ./src
RUN apk add --no-cache maven && mvn package -DskipTests -q

# --- Run stage ---
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

# Create non-root user for security
RUN addgroup -S repoinsight && adduser -S repoinsight -G repoinsight

COPY --from=build /app/target/backend-0.0.1-SNAPSHOT.jar app.jar

RUN chown repoinsight:repoinsight app.jar
USER repoinsight

EXPOSE 8080

ENTRYPOINT ["java", \
  "-Xms512m", "-Xmx1536m", \
  "--enable-native-access=ALL-UNNAMED", \
  "-jar", "app.jar"]