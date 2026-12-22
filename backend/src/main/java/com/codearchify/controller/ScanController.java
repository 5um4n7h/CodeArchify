package com.codearchify.controller;


import com.codearchify.config.UserIdentityFilter;
import com.codearchify.service.ProjectService;
import com.codearchify.service.ScanProgressService;
import com.codearchify.service.ScanQueryService;
import com.codearchify.service.ScanService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.net.URI;
import java.util.List;

@RestController
@RequestMapping("/api/projects/{projectId}/scans")
public class ScanController {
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
            @RequestAttribute(UserIdentityFilter.USER_ID_ATTR) String userId,
            @PathVariable String projectId,
            @RequestPart("file") MultipartFile file
    ) {
        projectService.requireOwnedProject(projectId, userId);
        if (file.isEmpty()) {
            throw new IllegalArgumentException("ZIP file is required");
        }

        // Service stores the upload safely, creates a Scan, and starts analysis.
        var scan = scanService.submit(projectId, file);

        return ResponseEntity.accepted()
                .location(URI.create(
                        "/api/projects/" + projectId + "/scans/" + scan.scanId()
                ))
                .body(new ScanAcceptedResponse(scan.scanId(), scan.status(), String.valueOf(scan.parsedJavaFiles())));
    }

    @GetMapping
    public List<ScanQueryService.ScanResponse> getScans(
            @RequestAttribute(UserIdentityFilter.USER_ID_ATTR) String userId,
            @PathVariable String projectId
    ) {
        projectService.requireOwnedProject(projectId, userId);
        return scanQueryService.getScans(projectId);
    }

    @GetMapping("/{scanId}")
    public ScanQueryService.ScanResponse getScan(
            @RequestAttribute(UserIdentityFilter.USER_ID_ATTR) String userId,
            @PathVariable String projectId,
            @PathVariable String scanId
    ) {
        projectService.requireOwnedProject(projectId, userId);
        return scanQueryService.getScan(projectId, scanId);
    }

    @GetMapping(path = "/{scanId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamScanProgress(
            @RequestAttribute(UserIdentityFilter.USER_ID_ATTR) String userId,
            @PathVariable String projectId,
            @PathVariable String scanId
    ) {
        projectService.requireOwnedProject(projectId, userId);
        scanQueryService.getScan(projectId, scanId);
        return scanProgressService.subscribe(scanId);
    }


    @PatchMapping("/{scanId}")
    public ResponseEntity<ScanQueryService.ScanResponse> renameScan(
            @RequestAttribute(UserIdentityFilter.USER_ID_ATTR) String userId,
            @PathVariable String projectId,
            @PathVariable String scanId,
            @RequestBody RenameScanRequest request
    ) {
        projectService.requireOwnedProject(projectId, userId);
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
            @RequestAttribute(UserIdentityFilter.USER_ID_ATTR) String userId,
            @PathVariable String projectId,
            @PathVariable String scanId
    ) {
        projectService.requireOwnedProject(projectId, userId);
        scanService.deleteScan(projectId, scanId);
        return ResponseEntity.noContent().build();
    }

    public record ScanAcceptedResponse(String scanId, String status, String scanDetails) {
    }

    public record RenameScanRequest(String name) {
    }
}