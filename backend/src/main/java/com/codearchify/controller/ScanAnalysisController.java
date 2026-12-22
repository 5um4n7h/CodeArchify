package com.codearchify.controller;

import com.codearchify.service.CircularDependencyService;
import com.codearchify.service.CircularDependencyService.CircularDependencyResponse;
import com.codearchify.service.CouplingMetricsService;
import com.codearchify.service.CouplingMetricsService.CouplingMetricsResponse;
import com.codearchify.service.ProjectService;
import com.codearchify.service.UnreachableCodeService;
import com.codearchify.service.UnreachableCodeService.UnreachableCodeResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;

@RestController
@RequestMapping("/api/projects/{projectId}/scans/{scanId}/analysis")
public class ScanAnalysisController {
    private final ProjectService projectService;
    private final CircularDependencyService circularDependencyService;
    private final UnreachableCodeService unreachableCodeService;
    private final CouplingMetricsService couplingMetricsService;

    public ScanAnalysisController(
            ProjectService projectService,
            CircularDependencyService circularDependencyService,
            UnreachableCodeService unreachableCodeService,
            CouplingMetricsService couplingMetricsService
    ) {
        this.projectService = projectService;
        this.circularDependencyService = circularDependencyService;
        this.unreachableCodeService = unreachableCodeService;
        this.couplingMetricsService = couplingMetricsService;
    }

    @GetMapping("/circular-dependencies")
    public CircularDependencyResponse getCircularDependencies(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String projectId,
            @PathVariable String scanId
    ) {
        projectService.requireOwnedProject(projectId, jwt.getSubject());
        return circularDependencyService.getCircularDependencies(projectId, scanId);
    }

    @GetMapping("/unreachable-code")
    public UnreachableCodeResponse getUnreachableCode(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String projectId,
            @PathVariable String scanId
    ) {
        projectService.requireOwnedProject(projectId, jwt.getSubject());
        return unreachableCodeService.getUnreachableCode(projectId, scanId);
    }

    @GetMapping("/coupling")
    public CouplingMetricsResponse getCouplingMetrics(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String projectId,
            @PathVariable String scanId,
            @RequestParam String nodeKind,
            @RequestParam String nodeId
    ) {
        projectService.requireOwnedProject(projectId, jwt.getSubject());
        return couplingMetricsService.getCouplingMetrics(projectId, scanId, nodeKind, nodeId);
    }
}
