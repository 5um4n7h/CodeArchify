# CodeArchify

CodeArchify is a full-stack code architecture analysis platform for Java projects. Upload a source ZIP, scan it asynchronously, and explore dependencies, architectural diagrams, circular dependencies, coupling metrics, unreachable methods, and graph impact analysis through a React interface.

## Features

- Project and scan management with authentication
- Java source parsing and graph construction
- Interactive architecture graph with node inspection
- Mermaid architecture diagrams
- Circular dependency detection
- Coupling metrics and unreachable-code analysis
- Real-time scan progress through server-sent events
- Scan and project renaming, deletion, and export

## Architecture

```text
React / TypeScript
        |
        | REST + SSE
        v
Spring Boot API ----> Redis streams ----> Spring Boot worker
        |                                      |
        +------------- Neo4j -----------------+
```

| Component | Technology |
|---|---|
| Frontend | React 19, TypeScript, Vite, React Flow, Mermaid |
| API | Spring Boot 4.2, Spring Security, JWT |
| Worker | Spring Boot, JavaParser |
| Datastore | Neo4j |
| Queue / progress | Redis Streams and Redis pub/sub |

## Repository Structure

```text
frontend/                 React user interface
backend/
  pom.xml                 Maven reactor
  codearchify-common/     Shared configuration and messaging types
  codearchify-api/        REST API, authentication, and graph queries
  codearchify-worker/     Async Java source scanner and graph writer
docker/start-all.sh       Runs the API and worker together
Dockerfile                Multi-stage frontend and backend build
```

## Prerequisites

- Java 25
- Maven Wrapper included in `backend/mvnw.cmd`
- Node.js and npm
- Redis
- Neo4j

## Local Development

1. Start Redis and Neo4j.

2. Configure the backend environment.

Create `backend/.env` if you need to override the defaults:

```properties
JWT_SECRET=replace-with-a-long-random-secret
NEO4J_URI=neo4j://localhost:7687
NEO4J_USERNAME=neo4j
NEO4J_PASSWORD=your-password
NEO4J_DATABASE=neo4j
REDIS_HOST=localhost
REDIS_PORT=6379
```

3. Start the API and worker in separate terminals.

API:

```powershell
cd backend\codearchify-api
..\mvnw.cmd spring-boot:run
```

Worker:

```powershell
cd backend\codearchify-worker
..\mvnw.cmd spring-boot:run
```

The API defaults to `http://localhost:8080`. The worker is configured as a non-web process.

4. Start the frontend.

```powershell
cd frontend
npm install
npm run dev
```

Vite serves the UI and proxies `/api` requests to `http://localhost:8080`.

## Configuration

| Variable | Default | Purpose |
|---|---|---|
| `JWT_SECRET` | empty | JWT signing secret; set it outside development |
| `NEO4J_URI` | Aura Neo4j URI | Neo4j connection URI |
| `NEO4J_USERNAME` | `9f622b18` | Neo4j username |
| `NEO4J_PASSWORD` | empty | Neo4j password |
| `NEO4J_DATABASE` | `9f622b18` | Neo4j database name |
| `REDIS_HOST` | `localhost` | Redis host |
| `REDIS_PORT` | `6379` | Redis port |
| `REDIS_USERNAME` | empty | Redis username |
| `REDIS_PASSWORD` | empty | Redis password |
| `REDIS_SSL_ENABLED` | `false` | Enable Redis TLS |
| `RATE_LIMIT_ENABLED` | `true` | Enable API rate limiting |
| `SCAN_MAX_ENTRIES` | `5000` | Maximum files in a submitted archive |
| `SCAN_MAX_TOTAL_BYTES` | `52428800` | Maximum archive size |
| `SCAN_MAX_ENTRY_BYTES` | `5242880` | Maximum size of one archive entry |

## Build

Build the complete backend and frontend from the repository root:

```powershell
docker build -t codearchify .
docker run --rm -p 8080:8080 `
  -e JWT_SECRET=replace-with-a-long-random-secret `
  -e NEO4J_URI=neo4j://host.docker.internal:7687 `
  -e NEO4J_USERNAME=neo4j `
  -e NEO4J_PASSWORD=your-password `
  -e REDIS_HOST=host.docker.internal `
  codearchify
```

Build artifacts:

```powershell
cd backend
.\mvnw.cmd package

cd ..\frontend
npm run build
```

## Tests

```powershell
cd backend
.\mvnw.cmd test

cd ..\frontend
npm run lint
npm run build
```
