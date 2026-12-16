# syntax=docker/dockerfile:1

# The jar is platform independent, so build it once on the build machine's own
# architecture even when the image is built for several.
FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle gradle
RUN ./gradlew --no-daemon --quiet help
COPY src src
RUN ./gradlew --no-daemon shadowJar

FROM eclipse-temurin:21-jre
LABEL org.opencontainers.image.title="mcpulse" \
      org.opencontainers.image.description="Minecraft server status CLI and Prometheus exporter" \
      org.opencontainers.image.source="https://github.com/ryanputraa/mcpulse" \
      org.opencontainers.image.licenses="MIT"
COPY --from=build /src/build/libs/mcpulse.jar /opt/mcpulse/mcpulse.jar
USER 65532:65532
EXPOSE 9940
ENTRYPOINT ["java", "-jar", "/opt/mcpulse/mcpulse.jar"]
CMD ["--help"]
