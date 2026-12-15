# Multi-stage build: web assets -> Spring Boot jar -> slim runtime image.
FROM node:22-alpine AS web
WORKDIR /src/web
COPY web/package.json web/package-lock.json ./
RUN npm ci
COPY web/ ./
RUN npm run build

FROM maven:3.9-eclipse-temurin-21 AS server
WORKDIR /src/server
COPY server/pom.xml ./
RUN mvn -B -q dependency:go-offline
COPY server/src ./src
COPY integrations /src/integrations
COPY --from=web /src/web/dist /src/web/dist
# Tests run in CI (they need git and an embedded PostgreSQL); the image only packages.
RUN mvn -B -q -Pwith-web -DskipTests package

FROM eclipse-temurin:21-jre
RUN apt-get update && apt-get install -y --no-install-recommends git && rm -rf /var/lib/apt/lists/* \
    && useradd --system --create-home fi \
    && mkdir -p /app/data && chown fi /app/data
# /app/data must exist and belong to fi: Docker copies this ownership into the new app-data volume,
# otherwise the volume is root-owned and the app cannot create /app/data/demo or /app/data/git.
USER fi
WORKDIR /app
COPY --from=server /src/server/target/feature-intelligence-server-*.jar app.jar
ENV FI_GIT_WORKSPACE=/app/data/git \
    FI_DEMO_DIR=/app/data/demo
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
