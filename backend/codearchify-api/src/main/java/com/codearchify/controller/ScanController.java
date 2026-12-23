package com.codearchify.controller;


import com.codearchify.service.ProjectService;
import com.codearchify.service.ScanProgressService;
import com.codearchify.service.ScanQueryService;
import com.codearchify.service.ScanService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.net.URI;
import java.util.List;

@RestController
@RequestMapping("/api/projects/{projectId}/scans")
public class ScanController {
    private static final Logger log = LoggerFactory.getLogger(ScanController.class);

    private final ProjectService projectService;
    private final ScanService scanService;
    private final ScanQueryService scanQueryService;
    private final ScanProgressService scanProgressService;

    public ScanController(
            ProjectService projectService,
            ScanService scanService,
            ScanQueryService scanQueryService,
            ScanProgressService scanProgressService
    ) {
        this.projectService = projectService;
        this.scanService = scanService;
        this.scanQueryService = scanQueryService;
        this.scanProgressService = scanProgressService;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ScanAcceptedResponse> upload(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String projectId,
            @RequestPart("file") MultipartFile file
    ) {
        projectService.requireOwnedProject(projectId, jwt.getSubject());
        log.info("Received scan upload request: projectId={}, sizeBytes={}", projectId, file.getSize());
        if (file.isEmpty()) {
            throw new IllegalArgumentException("ZIP file is required");
        }

        // Service stores the upload safely, creates a Scan, and starts analysis.
        var scan = scanService.submit(projectId, file);
        log.info("Accepted scan upload: projectId={}, scanId={}, status={}",
                projectId, scan.scanId(), scan.status());

        return ResponseEntity.accepted()
                .location(URI.create(
                        "/api/projects/" + projectId + "/scans/" + scan.scanId()
                ))
                .body(new ScanAcceptedResponse(scan.scanId(), scan.status(), String.valueOf(scan.parsedJavaFiles())));
    }

    @GetMapping
    public List<ScanQueryService.ScanResponse> getScans(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String projectId
    ) {
        projectService.requireOwnedProject(projectId, jwt.getSubject());
        return scanQueryService.getScans(projectId);
    }

    @GetMapping("/{scanId}")
    public ScanQueryService.ScanResponse getScan(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String projectId,
            @PathVariable String scanId
    ) {
        projectService.requireOwnedProject(projectId, jwt.getSubject());
        return scanQueryService.getScan(projectId, scanId);
    }

    @GetMapping(path = "/{scanId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamScanProgress(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String projectId,
            @PathVariable String scanId
    ) {
        projectService.requireOwnedProject(projectId, jwt.getSubject());
        scanQueryService.getScan(projectId, scanId);
        log.info("Opening scan progress stream: projectId={}, scanId={}", projectId, scanId);
        return scanProgressService.subscribe(scanId);
    }


    @PatchMapping("/{scanId}")
    public ResponseEntity<ScanQueryService.ScanResponse> renameScan(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String projectId,
            @PathVariable String scanId,
            @RequestBody RenameScanRequest request
    ) {
        projectService.requireOwnedProject(projectId, jwt.getSubject());
        return ResponseEntity.ok(
                scanService.renameScan(
                        projectId,
                        scanId,
                        request.name()
                )
        );
    }

    @DeleteMapping("/{scanId}")
    public ResponseEntity<Void> deleteScan(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String projectId,
            @PathVariable String scanId
    ) {
        projectService.requireOwnedProject(projectId, jwt.getSubject());
        scanService.deleteScan(projectId, scanId);
        return ResponseEntity.noContent().build();
    }

    public record ScanAcceptedResponse(String scanId, String status, String scanDetails) {
    }

    public record RenameScanRequest(String name) {
    }
}