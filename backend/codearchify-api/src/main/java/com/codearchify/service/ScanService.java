package com.codearchify.service;

import com.codearchify.config.Neo4jReadRetry;
import com.codearchify.dto.ScanJobMessage;
import com.codearchify.repository.ProjectRepository;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;

@Service
public class ScanService {
    private final ProjectRepository projectRepository;
    private final Neo4jClient neo4jClient;
    private final Neo4jReadRetry neo4jReadRetry;
    private final ScanJobPublisher scanJobPublisher;

    public ScanService(
            ProjectRepository projectRepository,
            Neo4jClient neo4jClient,
            Neo4jReadRetry neo4jReadRetry,
            ScanJobPublisher scanJobPublisher
    ) {
        this.projectRepository = projectRepository;
        this.neo4jClient = neo4jClient;
        this.neo4jReadRetry = neo4jReadRetry;
        this.scanJobPublisher = scanJobPublisher;
    }

    public ScanSubmission submit(String projectId, MultipartFile archive) {
        if (!neo4jReadRetry.execute(() -> projectRepository.existsById(projectId))) {
            throw new IllegalArgumentException("Project not found: " + projectId);
        }

        String scanId = UUID.randomUUID().toString();
        String scanName = "Scan " + UUID.randomUUID()
                .toString()
                .substring(0, 8);

        Path tempZipPath;
        try {
            tempZipPath = Files.createTempFile("codearchify-scan-", ".zip");
            archive.transferTo(tempZipPath);
        } catch (IOException e) {
            throw new IllegalArgumentException("Could not store uploaded ZIP", e);
        }

        neo4jClient.query("""
                            MATCH (p:Project {projectId: $projectId})
                            CREATE (p)-[:HAS_SCAN]->(s:Scan {
                            scanId: $scanId,
                            name: $name,
                            status: 'PENDING',
                            startedAt: datetime(),
                            analysisVersion: 'mvp-1'
                        })
                        """)
                .bind(projectId).to("projectId")
                .bind(scanId).to("scanId")
                .bind(scanName).to("name")
                .run();

        scanJobPublisher.publish(new ScanJobMessage(projectId, scanId, tempZipPath.toString()));

        return new ScanSubmission(scanId, "PENDING", 0);
    }

    public record ScanSubmission(
            String scanId,
            String status,
            int parsedJavaFiles
    ) {
    }

    public ScanQueryService.ScanResponse renameScan(
            String projectId,
            String scanId,
            String name
    ) {
        if (name == null || name.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Name cannot be blank"
            );
        }

        String normalizedName = name.trim();

        if (normalizedName.length() > 100) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Name cannot exceed 100 characters"
            );
        }

        Collection<Map<String, Object>> rows = neo4jClient.query("""
                                                MATCH (:Project {projectId: $projectId})
                              -[:HAS_SCAN]->(scan:Scan {scanId: $scanId})
                        SET scan.name = $name
                        RETURN scan.scanId AS scanId,
                               scan.name AS name,
                               scan.status AS status,
                               scan.startedAt AS startedAt,
                               scan.completedAt AS completedAt,
                               scan.parsedFileCount AS parsedFileCount,
                               scan.errorMessage AS errorMessage
                        """)
                .bind(projectId).to("projectId")
                .bind(scanId).to("scanId")
                .bind(normalizedName).to("name")
                .fetch()
                .all();

        if (rows.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Scan not found"
            );
        }

        Map<String, Object> row = rows.iterator().next();

        Object count = row.get("parsedFileCount");

        return new ScanQueryService.ScanResponse(
                row.get("scanId").toString(),
                row.get("name").toString(),
                row.get("status").toString(),
                row.get("startedAt") == null ? null : row.get("startedAt").toString(),
                row.get("completedAt") == null ? null : row.get("completedAt").toString(),
                count instanceof Number number ? number.intValue() : null,
                row.get("errorMessage") == null
                        ? null
                        : row.get("errorMessage").toString()
        );
    }

    public void deleteScan(String projectId, String scanId) {
        Collection<Map<String, Object>> rows = neo4jReadRetry.execute(() -> neo4jClient.query("""
                        MATCH (project:Project {projectId: $projectId})
                              -[:HAS_SCAN]->(scan:Scan {scanId: $scanId})
                        RETURN scan.scanId AS scanId
                        """)
                .bind(projectId).to("projectId")
                .bind(scanId).to("scanId")
                .fetch()
                .all());

        if (rows.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Scan not found"
            );
        }

        neo4jClient.query("""
                        MATCH (project:Project {projectId: $projectId})
                              -[:HAS_SCAN]->(scan:Scan {scanId: $scanId})
                        OPTIONAL MATCH (scan)-[:HAS_PACKAGE]->(pkg:Package)
                        OPTIONAL MATCH (pkg)-[:CONTAINS]->(type:Type)
                        OPTIONAL MATCH (type)-[:DECLARES]->(method:Method)
                        OPTIONAL MATCH (method)-[:INPUT|OUTPUT]->(detail)
                        WITH collect(DISTINCT scan) +
                             collect(DISTINCT pkg) +
                             collect(DISTINCT type) +
                             collect(DISTINCT method) +
                             collect(DISTINCT detail) AS nodes
                        UNWIND nodes AS node
                        WITH DISTINCT node
                        WHERE node IS NOT NULL
                        DETACH DELETE node
                        """)
                .bind(projectId).to("projectId")
                .bind(scanId).to("scanId")
                .run();
    }


}