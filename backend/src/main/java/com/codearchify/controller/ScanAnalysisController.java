package com.codearchify.controller;

import com.codearchify.service.CircularDependencyService;
import com.codearchify.service.CircularDependencyService.CircularDependencyResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/projects/{projectId}/scans/{scanId}/analysis")
public class ScanAnalysisController {
    private final CircularDependencyService circularDependencyService;

    public ScanAnalysisController(CircularDependencyService circularDependencyService) {
        this.circularDependencyService = circularDependencyService;
    }

    @GetMapping("/circular-dependencies")
    public CircularDependencyResponse getCircularDependencies(
            @PathVariable String projectId,
            @PathVariable String scanId
    ) {
        return circularDependencyService.getCircularDependencies(projectId, scanId);
    }
}
