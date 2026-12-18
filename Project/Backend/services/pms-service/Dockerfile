# syntax=docker/dockerfile:1
# Build from Project/Backend (the build context), so the parent pom and shared libraries are available:
#   docker build -f services/pms-service/Dockerfile -t pp/pms-service .
#
# Run locally:
#   docker run --rm -p 8085:8085 -e SPRING_PROFILES_ACTIVE=local \
#     -e PMS_DB_URL=jdbc:postgresql://host.docker.internal:5432/pms \
#     -e PMS_DB_USER=pms -e PMS_DB_PASSWORD=<password> \
#     -e KAFKA_BOOTSTRAP_SERVERS=host.docker.internal:9092 \
#     -e PMS_RESPONDER_ENABLED=true -e EUREKA_ENABLED=false \
#     pp/pms-service

FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY . .
RUN ls -la /src && head -n 20 /src/pom.xml
RUN chmod +x ./mvnw
RUN --mount=type=cache,target=/root/.m2 \
    ./mvnw -B -q -pl services/pms-service -am package -DskipTests

FROM eclipse-temurin:21-jre
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system app \
    && useradd --system --gid app app

WORKDIR /app
COPY --from=build --chown=app:app /src/services/pms-service/target/pms-service.jar app.jar

ENV SERVER_PORT=8086 \
    JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -XX:+ExitOnOutOfMemoryError" \
    TZ=UTC

USER app
EXPOSE 8085

HEALTHCHECK --interval=15s --timeout=3s --start-period=60s --retries=5 \
  CMD curl -fs "http://localhost:${SERVER_PORT}/actuator/health/readiness" || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar app.jar"]