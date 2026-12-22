package com.codearchify.controller;

import com.codearchify.dto.GraphResponse;
import com.codearchify.service.ProjectService;
import com.codearchify.service.ScanGraphQueryService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/projects/{projectId}/scans/{scanId}/graph")
public class ScanGraphController {
    private final ProjectService projectService;
    private final ScanGraphQueryService graphQueryService;

    public ScanGraphController(
            ProjectService projectService,
            ScanGraphQueryService graphQueryService
    ) {
        this.projectService = projectService;
        this.graphQueryService = graphQueryService;
    }

    @GetMapping
    public GraphResponse getInitialGraph(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String projectId,
            @PathVariable String scanId
    ) {
        projectService.requireOwnedProject(projectId, jwt.getSubject());
        return graphQueryService.getInitialGraph(projectId, scanId);
    }

    @GetMapping("/nodes/{kind}/{nodeId}/children")
    public GraphResponse getChildren(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String projectId,
            @PathVariable String scanId,
            @PathVariable String kind,
            @PathVariable String nodeId
    ) {
        projectService.requireOwnedProject(projectId, jwt.getSubject());
        return graphQueryService.getChildren(projectId, scanId, kind, nodeId);
    }

    @GetMapping("/nodes/{kind}/{nodeId}/impact")
    public ScanGraphQueryService.ImpactResponse getImpact(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String projectId,
            @PathVariable String scanId,
            @PathVariable String kind,
            @PathVariable String nodeId
    ) {
        projectService.requireOwnedProject(projectId, jwt.getSubject());
        return graphQueryService.getImpact(projectId, scanId, kind, nodeId);
    }

    @GetMapping("/nodes/METHOD/{nodeId}/calls")
    public ScanGraphQueryService.CallHierarchyResponse getMethodCallHierarchy(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String projectId,
            @PathVariable String scanId,
            @PathVariable String nodeId
    ) {
        projectService.requireOwnedProject(projectId, jwt.getSubject());
        return graphQueryService.getMethodCallHierarchy(projectId, scanId, nodeId);
    }
}
