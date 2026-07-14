FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
RUN mvn -q dependency:go-offline
COPY src ./src
RUN mvn -q package -DskipTests
FROM eclipse-temurin:21-jre
WORKDIR /srv
COPY --from=build /build/target/driver-insights-app-0.1.0.jar app.jar
EXPOSE 8080
CMD ["java", "-jar", "app.jar"]
