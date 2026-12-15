# Build from Project/Backend (the build context), so the parent pom and the shared libraries are available:
#   docker build -f infrastructure/discovery/Dockerfile -t pp/discovery .
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY . .
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q -pl infrastructure/discovery -am package -DskipTests

FROM eclipse-temurin:21-jre
RUN groupadd --system app && useradd --system --gid app app
WORKDIR /app
COPY --from=build /src/infrastructure/discovery/target/discovery.jar app.jar
USER app
EXPOSE 8761
HEALTHCHECK --interval=15s --timeout=3s --start-period=60s --retries=5 \
  CMD curl -fs http://localhost:8761/actuator/health || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "app.jar"]
