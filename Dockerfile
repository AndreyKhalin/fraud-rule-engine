FROM maven:3.9-eclipse-temurin-25 AS build
WORKDIR /build
COPY pom.xml .
COPY src/main src/main
RUN mvn -B -ntp -Dmaven.test.skip=true package

FROM eclipse-temurin:25-jre
COPY --from=build /build/target/fraud-rule-engine-1.0-SNAPSHOT.jar /app.jar
USER 10001
ENTRYPOINT ["java","-jar","/app.jar"]
