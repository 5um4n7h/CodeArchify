package com.codearchify.controller;

import com.codearchify.service.ArchitectureDiagramService;
import com.codearchify.service.ArchitectureDiagramService.DiagramResponse;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/projects/{projectId}/scans/{scanId}/diagrams")
public class ArchitectureDiagramController {
    private final ArchitectureDiagramService diagramService;

    public ArchitectureDiagramController(
            ArchitectureDiagramService diagramService
    ) {
        this.diagramService = diagramService;
    }

    @GetMapping("/architecture")
    public DiagramResponse getArchitectureDiagram(
            @PathVariable String projectId,
            @PathVariable String scanId
    ) {
        return diagramService.getArchitectureDiagram(projectId, scanId);
    }
}