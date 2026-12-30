FROM maven:3.10.0-eclipse-temurin-27 AS build
ARG MODULE
WORKDIR /src
COPY pom.xml .
COPY contracts contracts
COPY telemetry telemetry
COPY platform-service platform-service
COPY graphql-service graphql-service
COPY event-worker event-worker
RUN mvn -B -ntp -pl "${MODULE}" -am package -DskipTests && cp "${MODULE}"/target/"${MODULE}"-0.1.0-SNAPSHOT.jar /app.jar

FROM eclipse-temurin:27-jre
WORKDIR /app
COPY --from=build /app.jar .
USER 10001
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
