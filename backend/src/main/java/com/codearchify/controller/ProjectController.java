package com.codearchify.controller;

import com.codearchify.entity.Project;
import com.codearchify.service.ProjectService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.time.Instant;
import java.util.List;

@RestController
@RequestMapping("/api/projects")
public class ProjectController {
    private final ProjectService projectService;

    public ProjectController(ProjectService projectService) {
        this.projectService = projectService;
    }

    @PostMapping
    public ResponseEntity<ProjectResponse> createProject(
            @AuthenticationPrincipal Jwt jwt,
            @RequestBody CreateProjectRequest request
    ) {
        if (request.name() == null || request.name().isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Project name is required"
            );
        }

        Project project = projectService.create(jwt.getSubject(), request.name(), request.description());

        return ResponseEntity
                .created(URI.create("/api/projects/" + project.getProjectId()))
                .body(toResponse(project));
    }

    @GetMapping
    public List<ProjectResponse> getProjects(
            @AuthenticationPrincipal Jwt jwt
    ) {
        return projectService.findAllByUserId(jwt.getSubject())
                .stream()
                .map(this::toResponse)
                .toList();
    }

    @GetMapping("/{projectId}")
    public ProjectResponse getProject(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String projectId
    ) {
        Project project = projectService.findByIdAndUserId(projectId, jwt.getSubject())
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Project not found"
                ));

        return toResponse(project);
    }

    @PatchMapping("/{projectId}")
    public ResponseEntity<ProjectResponse> renameProject(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String projectId,
            @RequestBody RenameProjectRequest request
    ) {
        Project project = projectService.renameProject(projectId, jwt.getSubject(), request.name());

        return ResponseEntity.ok(
                new ProjectResponse(
                        project.getProjectId(),
                        project.getName(),
                        project.getDescription(),
                        project.getCreatedAt()
                )
        );
    }

    @DeleteMapping("/{projectId}")
    public ResponseEntity<Void> deleteProject(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String projectId
    ) {
        projectService.deleteProject(projectId, jwt.getSubject());
        return ResponseEntity.noContent().build();
    }

    private ProjectResponse toResponse(Project project) {
        return new ProjectResponse(
                project.getProjectId(),
                project.getName(),
                project.getDescription(),
                project.getCreatedAt()
        );
    }

    public record CreateProjectRequest(String name, String description) {
    }

    public record ProjectResponse(
            String projectId,
            String name,
            String description,
            Instant createdAt
    ) {
    }

    public record RenameProjectRequest(String name) {
    }

}