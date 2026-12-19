package com.codearchify.service;

import com.codearchify.entity.Project;
import com.codearchify.repository.ProjectRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class ProjectService {
    private final ProjectRepository repository;

    public ProjectService(ProjectRepository repository) {
        this.repository = repository;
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
}