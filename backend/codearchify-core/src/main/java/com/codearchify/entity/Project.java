package com.codearchify.entity;

import org.springframework.data.neo4j.core.schema.Id;
import org.springframework.data.neo4j.core.schema.Node;

import java.time.Instant;

@Node("Project")
public class Project {
    @Id
    private String projectId;

    private String userId;
    private String name;
    private String description;
    private Instant createdAt;

    protected Project() {
        // Used by Spring Data Neo4j
    }

    public Project(String projectId, String userId, String name, String description, Instant createdAt) {
        this.projectId = projectId;
        this.userId = userId;
        this.name = name;
        this.description = description;
        this.createdAt = createdAt;
    }

    public String getProjectId() { return projectId; }
    public String getUserId() { return userId; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getDescription() { return description; }
    public Instant getCreatedAt() { return createdAt; }
}