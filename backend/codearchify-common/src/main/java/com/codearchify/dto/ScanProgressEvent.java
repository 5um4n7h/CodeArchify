package com.codearchify.dto;

public record ScanProgressEvent(
        String scanId,
        String status,
        int parsedFiles,
        int totalFiles,
        int percentage,
        String errorMessage
) {
}
