FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY . .
RUN bash gradlew --no-daemon -q bootJar -x test

FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 app
USER app
COPY --from=build /src/build/libs/*.jar /app/app.jar
EXPOSE 8080 9090
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
