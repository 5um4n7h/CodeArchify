
# Build the React UI and both Spring Boot applications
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

RUN apk update \
    && apk upgrade --no-cache \
    && apk add --no-cache bash tini

WORKDIR /app

COPY --from=backend-build /workspace/backend/codearchify-api/target/codearchify-api-*.jar api.jar
COPY --from=backend-build /workspace/backend/codearchify-worker/target/codearchify-worker-*.jar worker.jar
COPY docker/start-all.sh /usr/local/bin/start-all.sh

# Create a dedicated non-root user
RUN addgroup -S -g 10001 appgroup \
    && adduser -S -D -H -u 10001 -G appgroup appuser \
    && chown -R appuser:appgroup /app \
    && chmod 755 /usr/local/bin/start-all.sh

# Run both applications without root privileges
USER 10001:10001

EXPOSE 8080

ENTRYPOINT ["/sbin/tini", "--", "/usr/local/bin/start-all.sh"]
