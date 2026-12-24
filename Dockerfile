# Build the React UI and Spring Boot API
FROM eclipse-temurin:25-jdk-alpine AS backend-build

RUN apk add --no-cache nodejs npm

WORKDIR /workspace

COPY frontend/ /workspace/frontend/
COPY backend/ /workspace/backend/

WORKDIR /workspace/frontend
RUN npm ci
RUN npm run build


WORKDIR /workspace/backend
RUN chmod +x mvnw
RUN ./mvnw -B -pl codearchify-api -am package -DskipTests


# Runtime
FROM eclipse-temurin:25-jre-alpine

WORKDIR /app

COPY --from=backend-build /workspace/backend/codearchify-api/target/codearchify-api-*.jar app.jar

# Create a dedicated non-root user
RUN addgroup -S -g 10001 appgroup \
    && adduser -S -D -H -u 10001 -G appgroup appuser \
    && chown -R appuser:appgroup /app

# Run the application without root privileges
USER 10001:10001

EXPOSE 8080

ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/app.jar"]
