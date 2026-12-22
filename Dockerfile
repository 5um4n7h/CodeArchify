# Build the React UI and both Spring Boot applications in the Maven reactor
FROM eclipse-temurin:25-jdk-alpine AS backend-build

RUN apk add --no-cache nodejs npm

WORKDIR /workspace

COPY frontend/ /workspace/frontend/
COPY backend/ /workspace/backend/

WORKDIR /workspace/frontend
RUN npm ci

WORKDIR /workspace/backend
RUN chmod +x mvnw
RUN ./mvnw -B -pl codearchify-api,codearchify-worker -am package -DskipTests

# Runtime
FROM eclipse-temurin:25-jre-alpine
RUN apk add --no-cache bash tini
WORKDIR /app

COPY --from=backend-build /workspace/backend/codearchify-api/target/codearchify-api-*.jar api.jar
COPY --from=backend-build /workspace/backend/codearchify-worker/target/codearchify-worker-*.jar worker.jar
COPY docker/start-all.sh /usr/local/bin/start-all.sh
RUN chmod +x /usr/local/bin/start-all.sh

EXPOSE 8080

ENTRYPOINT ["/sbin/tini", "--", "/usr/local/bin/start-all.sh"]
