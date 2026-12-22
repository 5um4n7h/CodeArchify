package com.codearchify.controller;

import com.codearchify.config.UserIdentityFilter;
import com.codearchify.entity.Project;
import com.codearchify.service.ProjectService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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
            @RequestAttribute(UserIdentityFilter.USER_ID_ATTR) String userId,
            @RequestBody CreateProjectRequest request
    ) {
        if (request.name() == null || request.name().isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Project name is required"
            );
        }

        Project project = projectService.create(userId, request.name(), request.description());

        return ResponseEntity
                .created(URI.create("/api/projects/" + project.getProjectId()))
                .body(toResponse(project));
    }

    @GetMapping
    public List<ProjectResponse> getProjects(
            @RequestAttribute(UserIdentityFilter.USER_ID_ATTR) String userId
    ) {
        return projectService.findAllByUserId(userId)
                .stream()
                .map(this::toResponse)
                .toList();
    }

    @GetMapping("/{projectId}")
    public ProjectResponse getProject(
            @RequestAttribute(UserIdentityFilter.USER_ID_ATTR) String userId,
            @PathVariable String projectId
    ) {
        Project project = projectService.findByIdAndUserId(projectId, userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Project not found"
                ));

        return toResponse(project);
    }

    @PatchMapping("/{projectId}")
    public ResponseEntity<ProjectResponse> renameProject(
            @RequestAttribute(UserIdentityFilter.USER_ID_ATTR) String userId,
            @PathVariable String projectId,
            @RequestBody RenameProjectRequest request
    ) {
        Project project = projectService.renameProject(projectId, userId, request.name());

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
            @RequestAttribute(UserIdentityFilter.USER_ID_ATTR) String userId,
            @PathVariable String projectId
    ) {
        projectService.deleteProject(projectId, userId);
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