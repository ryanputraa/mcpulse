FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY . .
RUN ./gradlew --no-daemon shadowJar

FROM eclipse-temurin:21-jre
COPY --from=build /src/build/libs/mcpulse.jar /opt/mcpulse.jar
EXPOSE 9940
USER 65532
ENTRYPOINT ["java", "-jar", "/opt/mcpulse.jar"]
CMD ["--help"]
