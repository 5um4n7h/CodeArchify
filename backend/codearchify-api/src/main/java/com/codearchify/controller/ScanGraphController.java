package com.codearchify.controller;

import com.codearchify.dto.GraphResponse;
import com.codearchify.service.ProjectService;
import com.codearchify.service.ScanGraphQueryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/projects/{projectId}/scans/{scanId}/graph")
public class ScanGraphController {
    private static final Logger log = LoggerFactory.getLogger(ScanGraphController.class);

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
        long startedAt = System.nanoTime();
        log.info("Loading initial graph: projectId={}, scanId={}", projectId, scanId);
        GraphResponse graph = graphQueryService.getInitialGraph(projectId, scanId);
        log.info("Initial graph response ready: projectId={}, scanId={}, nodes={}, edges={}, elapsedMs={}",
                projectId, scanId, graph.nodes().size(), graph.edges().size(),
                (System.nanoTime() - startedAt) / 1_000_000);
        return graph;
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
        long startedAt = System.nanoTime();
        log.info("Loading graph children: projectId={}, scanId={}, kind={}, nodeId={}",
                projectId, scanId, kind, nodeId);
        GraphResponse graph = graphQueryService.getChildren(projectId, scanId, kind, nodeId);
        log.info("Graph children response ready: scanId={}, kind={}, nodes={}, edges={}, elapsedMs={}",
                scanId, kind, graph.nodes().size(), graph.edges().size(),
                (System.nanoTime() - startedAt) / 1_000_000);
        return graph;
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
