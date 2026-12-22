package com.codearchify.controller;

import com.codearchify.config.UserIdentityFilter;
import com.codearchify.service.ArchitectureDiagramService;
import com.codearchify.service.ArchitectureDiagramService.DiagramResponse;
import com.codearchify.service.ProjectService;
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
            @RequestAttribute(UserIdentityFilter.USER_ID_ATTR) String userId,
            @PathVariable String projectId,
            @PathVariable String scanId
    ) {
        projectService.requireOwnedProject(projectId, userId);
        return diagramService.getArchitectureDiagram(projectId, scanId);
    }
}