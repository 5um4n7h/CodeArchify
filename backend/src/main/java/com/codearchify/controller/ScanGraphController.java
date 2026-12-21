package com.codearchify.controller;

import com.codearchify.dto.GraphResponse;
import com.codearchify.service.ScanGraphQueryService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/projects/{projectId}/scans/{scanId}/graph")
public class ScanGraphController {
    private final ScanGraphQueryService graphQueryService;

    public ScanGraphController(ScanGraphQueryService graphQueryService) {
        this.graphQueryService = graphQueryService;
    }

    @GetMapping
    public GraphResponse getInitialGraph(
            @PathVariable String projectId,
            @PathVariable String scanId
    ) {
        return graphQueryService.getInitialGraph(projectId, scanId);
    }

    @GetMapping("/nodes/{kind}/{nodeId}/children")
    public GraphResponse getChildren(
            @PathVariable String projectId,
            @PathVariable String scanId,
            @PathVariable String kind,
            @PathVariable String nodeId
    ) {
        return graphQueryService.getChildren(projectId, scanId, kind, nodeId);
    }

    @GetMapping("/nodes/{kind}/{nodeId}/impact")
    public ScanGraphQueryService.ImpactResponse getImpact(
            @PathVariable String projectId,
            @PathVariable String scanId,
            @PathVariable String kind,
            @PathVariable String nodeId
    ) {
        return graphQueryService.getImpact(projectId, scanId, kind, nodeId);
    }

    @GetMapping("/nodes/METHOD/{nodeId}/calls")
    public ScanGraphQueryService.CallHierarchyResponse getMethodCallHierarchy(
            @PathVariable String projectId,
            @PathVariable String scanId,
            @PathVariable String nodeId
    ) {
        return graphQueryService.getMethodCallHierarchy(projectId, scanId, nodeId);
    }
}
