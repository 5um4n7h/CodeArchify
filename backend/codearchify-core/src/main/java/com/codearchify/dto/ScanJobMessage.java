package com.codearchify.dto;

public record ScanJobMessage(
        String projectId,
        String scanId,
        String zipPath
) {
}
