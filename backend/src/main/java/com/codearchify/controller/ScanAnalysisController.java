package com.codearchify.controller;

import com.codearchify.service.CircularDependencyService;
import com.codearchify.service.CircularDependencyService.CircularDependencyResponse;
import com.codearchify.service.CouplingMetricsService;
import com.codearchify.service.CouplingMetricsService.CouplingMetricsResponse;
import com.codearchify.service.UnreachableCodeService;
import com.codearchify.service.UnreachableCodeService.UnreachableCodeResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/projects/{projectId}/scans/{scanId}/analysis")
public class ScanAnalysisController {
    private final CircularDependencyService circularDependencyService;
    private final UnreachableCodeService unreachableCodeService;
    private final CouplingMetricsService couplingMetricsService;

    public ScanAnalysisController(
            CircularDependencyService circularDependencyService,
            UnreachableCodeService unreachableCodeService,
            CouplingMetricsService couplingMetricsService
    ) {
        this.circularDependencyService = circularDependencyService;
        this.unreachableCodeService = unreachableCodeService;
        this.couplingMetricsService = couplingMetricsService;
    }

    @GetMapping("/circular-dependencies")
    public CircularDependencyResponse getCircularDependencies(
            @PathVariable String projectId,
            @PathVariable String scanId
    ) {
        return circularDependencyService.getCircularDependencies(projectId, scanId);
    }

    @GetMapping("/unreachable-code")
    public UnreachableCodeResponse getUnreachableCode(
            @PathVariable String projectId,
            @PathVariable String scanId
    ) {
        return unreachableCodeService.getUnreachableCode(projectId, scanId);
    }

    @GetMapping("/coupling")
    public CouplingMetricsResponse getCouplingMetrics(
            @PathVariable String projectId,
            @PathVariable String scanId,
            @RequestParam String nodeKind,
            @RequestParam String nodeId
    ) {
        return couplingMetricsService.getCouplingMetrics(projectId, scanId, nodeKind, nodeId);
    }
}
