# Build from Project/Backend (the build context), so the parent pom and the shared libraries are available:
#   docker build -f services/pms-service/Dockerfile -t pp/pms-service .
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY . .
RUN chmod +x ./mvnw

RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q -pl services/pms-service -am package -DskipTests

FROM eclipse-temurin:21-jre
# Install curl
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*

# Create non-root application user
RUN groupadd --system app \
    && useradd --system --gid app app

WORKDIR /app

COPY --from=build /src/services/pms-service/target/pms-service.jar app.jar

ENV SERVER_PORT=8085 \
    JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -XX:+ExitOnOutOfMemoryError" \
    TZ=UTC

USER app
EXPOSE 8085
HEALTHCHECK --interval=15s --timeout=3s --start-period=60s --retries=5 \
  CMD curl -fs http://localhost:8085/actuator/health || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "app.jar"]
