package com.codearchify.controller;


import com.codearchify.service.ScanQueryService;
import com.codearchify.service.ScanService;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.net.URI;
import java.util.List;

@RestController
@RequestMapping("/api/projects/{projectId}/scans")
public class ScanController {
    private final ScanService scanService;
    private final ScanQueryService scanQueryService;

    public ScanController(
            ScanService scanService,
            ScanQueryService scanQueryService
    ) {
        this.scanService = scanService;
        this.scanQueryService = scanQueryService;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ScanAcceptedResponse> upload(
            @PathVariable String projectId,
            @RequestPart("file") MultipartFile file
    ) {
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
            @PathVariable String projectId
    ) {
        return scanQueryService.getScans(projectId);
    }

    @GetMapping("/{scanId}")
    public ScanQueryService.ScanResponse getScan(
            @PathVariable String projectId,
            @PathVariable String scanId
    ) {
        return scanQueryService.getScan(projectId, scanId);
    }


    @PatchMapping("/{scanId}")
    public ResponseEntity<ScanQueryService.ScanResponse> renameScan(
            @PathVariable String projectId,
            @PathVariable String scanId,
            @RequestBody RenameScanRequest request
    ) {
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
            @PathVariable String projectId,
            @PathVariable String scanId
    ) {
        scanService.deleteScan(projectId, scanId);
        return ResponseEntity.noContent().build();
    }

    public record ScanAcceptedResponse(String scanId, String status, String scanDetails) {
    }

    public record RenameScanRequest(String name) {
    }
}