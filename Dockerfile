# Build every module once. The build layer is shared by all service images.
FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY . .
RUN mvn -B -q -DskipTests -Dmaven.test.skip=true package

FROM eclipse-temurin:21-jre
WORKDIR /app
ARG MODULE
ARG JAR
COPY --from=build /workspace/${MODULE}/target/${JAR} /app/app.jar
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
