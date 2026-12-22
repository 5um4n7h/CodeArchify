# Build the React UI and Spring Boot API in the Maven reactor
FROM eclipse-temurin:25-jdk-alpine AS backend-build

RUN apk add --no-cache nodejs npm

WORKDIR /workspace

COPY frontend/ /workspace/frontend/
COPY backend/ /workspace/backend/

WORKDIR /workspace/frontend
RUN npm ci

WORKDIR /workspace/backend
RUN chmod +x mvnw
RUN ./mvnw -B -pl codearchify-api -am package -DskipTests

# Runtime
FROM eclipse-temurin:25-jre-alpine
WORKDIR /app

COPY --from=backend-build /workspace/backend/codearchify-api/target/codearchify-api-*.jar app.jar

EXPOSE 8080

ENTRYPOINT ["sh", "-c", "exec java -XX:MaxRAMPercentage=75.0 -Dserver.port=${PORT:-8080} -jar app.jar"]
