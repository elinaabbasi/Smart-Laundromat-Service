# Stage 1: build the app with Maven and Java 21.
FROM maven:3.9-eclipse-temurin-21 AS build

WORKDIR /app
# Download the dependencies first, so Docker can reuse them between builds.
COPY pom.xml .
RUN mvn dependency:go-offline -B

# Copy the source code and build the jar. The tests are run separately.
COPY src ./src
RUN mvn clean package -DskipTests

# Stage 2: a smaller image that only runs the jar.
FROM eclipse-temurin:21-jre

# curl is used by the container health check.
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app
# Copy the built jar from stage 1.
COPY --from=build /app/target/*.jar app.jar

# The app listens on port 8080.
EXPOSE 8080

ENTRYPOINT ["java", "-jar", "app.jar"]