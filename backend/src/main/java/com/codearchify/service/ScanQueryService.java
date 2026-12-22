package com.codearchify.service;

import com.codearchify.config.Neo4jReadRetry;
import com.codearchify.repository.ProjectRepository;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

@Service
public class ScanQueryService {
    private final Neo4jClient neo4jClient;
    private final ProjectRepository projectRepository;
    private final Neo4jReadRetry neo4jReadRetry;

    public ScanQueryService(
            Neo4jClient neo4jClient,
            ProjectRepository projectRepository,
            Neo4jReadRetry neo4jReadRetry
    ) {
        this.neo4jClient = neo4jClient;
        this.projectRepository = projectRepository;
        this.neo4jReadRetry = neo4jReadRetry;
    }

    public List<ScanResponse> getScans(String projectId) {
        requireProject(projectId);

        return neo4jReadRetry.execute(() -> neo4jClient.query("""
                                         MATCH (p:Project {projectId: $projectId})-[:HAS_SCAN]->(s:Scan)
                                         RETURN s.scanId AS scanId,
                        coalesce(s.name, 'Scan') AS name,
                        s.status AS status,
                        s.startedAt AS startedAt,
                        s.completedAt AS completedAt,
                        s.parsedFileCount AS parsedFileCount,
                        s.errorMessage AS errorMessage
                                         ORDER BY s.startedAt DESC
                        """)
                .bind(projectId).to("projectId")
                .fetch()
                .all()
        )
                .stream()
                .map(this::toResponse)
                .toList();
    }

    public ScanResponse getScan(String projectId, String scanId) {
        requireProject(projectId);

        Map<String, Object> row = neo4jReadRetry.execute(() -> neo4jClient.query("""
                        MATCH (p:Project {projectId: $projectId})-[:HAS_SCAN]->(s:Scan {scanId: $scanId})
                        RETURN s.scanId AS scanId,
                        coalesce(s.name, 'Scan') AS name,
                        s.status AS status,
                        s.startedAt AS startedAt,
                        s.completedAt AS completedAt,
                        s.parsedFileCount AS parsedFileCount,
                        s.errorMessage AS errorMessage
                        """)
                .bind(projectId).to("projectId")
                .bind(scanId).to("scanId")
                .fetch()
                .one()
        )
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Scan not found for this project"
                ));

        return toResponse(row);
    }

    private void requireProject(String projectId) {
        if (!neo4jReadRetry.execute(() -> projectRepository.existsById(projectId))) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND, "Project not found"
            );
        }
    }

    private ScanResponse toResponse(Map<String, Object> row) {
        Object count = row.get("parsedFileCount");

        return new ScanResponse(
                stringValue(row.get("scanId")),
                stringValue(row.get("name")),
                stringValue(row.get("status")),
                stringValue(row.get("startedAt")),
                stringValue(row.get("completedAt")),
                count instanceof Number number ? number.intValue() : null,
                stringValue(row.get("errorMessage"))
        );
    }

    private String stringValue(Object value) {
        return value == null ? null : value.toString();
    }

    public record ScanResponse(
            String scanId,
            String name,
            String status,
            String startedAt,
            String completedAt,
            Integer parsedFileCount,
            String errorMessage
    ) {
    }
}