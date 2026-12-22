package com.codearchify.controller;

import com.codearchify.service.ArchitectureDiagramService;
import com.codearchify.service.ArchitectureDiagramService.DiagramResponse;
import com.codearchify.service.ProjectService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/projects/{projectId}/scans/{scanId}/diagrams")
public class ArchitectureDiagramController {
    private final ProjectService projectService;
    private final ArchitectureDiagramService diagramService;

    public ArchitectureDiagramController(
            ProjectService projectService,
            ArchitectureDiagramService diagramService
    ) {
        this.projectService = projectService;
        this.diagramService = diagramService;
    }

    @GetMapping("/architecture")
    public DiagramResponse getArchitectureDiagram(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String projectId,
            @PathVariable String scanId
    ) {
        projectService.requireOwnedProject(projectId, jwt.getSubject());
        return diagramService.getArchitectureDiagram(projectId, scanId);
    }
}