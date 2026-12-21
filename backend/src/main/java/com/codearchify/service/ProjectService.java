package com.codearchify.service;

import com.codearchify.entity.Project;
import com.codearchify.repository.ProjectRepository;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class ProjectService {
    private final ProjectRepository repository;
    private final Neo4jClient neo4jClient;

    public ProjectService(
            ProjectRepository repository,
            Neo4jClient neo4jClient
    ) {
        this.repository = repository;
        this.neo4jClient = neo4jClient;
    }

    public Project create(String name, String description) {
        var project = new Project(
                UUID.randomUUID().toString(),
                name.trim(),
                description,
                Instant.now()
        );

        return repository.save(project);
    }

    public List<Project> findAll() {
        return repository.findAll();
    }

    public Optional<Project> findById(String projectId) {
        return repository.findById(projectId);
    }

    @Transactional
    public Project renameProject(String projectId, String name) {
        String normalizedName = normalizeName(name);

        Project project = repository
                .findById(projectId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Project not found"
                ));

        project.setName(normalizedName);
        return repository.save(project);
    }

    @Transactional
    public void deleteProject(String projectId) {
        if (!repository.existsById(projectId)) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Project not found"
            );
        }

        neo4jClient.query("""
                        MATCH (project:Project {projectId: $projectId})
                        OPTIONAL MATCH (project)-[:HAS_SCAN]->(scan:Scan)
                        OPTIONAL MATCH (scan)-[:HAS_PACKAGE]->(pkg:Package)
                        OPTIONAL MATCH (pkg)-[:CONTAINS]->(type:Type)
                        OPTIONAL MATCH (type)-[:DECLARES]->(method:Method)
                        OPTIONAL MATCH (method)-[:INPUT|OUTPUT]->(detail)
                        WITH collect(DISTINCT project) +
                             collect(DISTINCT scan) +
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
                .run();
    }

    private String normalizeName(String name) {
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

        return normalizedName;
    }
}