package com.codearchify.repository;

import com.codearchify.entity.Project;
import org.springframework.data.neo4j.repository.Neo4jRepository;

import java.util.List;
import java.util.Optional;

public interface ProjectRepository extends Neo4jRepository<Project, String> {
    List<Project> findAllByUserId(String userId);
    Optional<Project> findByProjectIdAndUserId(String projectId, String userId);
    boolean existsByProjectIdAndUserId(String projectId, String userId);
}