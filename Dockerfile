FROM maven:3.9.16-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
COPY common common
COPY scheduler scheduler
COPY receiver receiver
RUN mvn -B -ntp package -DskipTests
FROM eclipse-temurin:21-jre AS scheduler
WORKDIR /app
COPY --from=build /build/scheduler/target/scheduler-1.0.0.jar app.jar
USER 10001
ENTRYPOINT ["java","-jar","app.jar"]
FROM eclipse-temurin:21-jre AS receiver
WORKDIR /app
COPY --from=build /build/receiver/target/receiver-1.0.0.jar app.jar
USER 10001
ENTRYPOINT ["java","-jar","app.jar"]
