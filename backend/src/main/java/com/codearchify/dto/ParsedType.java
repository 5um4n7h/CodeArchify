package com.codearchify.dto;

import java.util.List;

public record ParsedType(
        String packageName,
        String qualifiedName,
        String name,
        String kind,
        List<String> extendedTypes,
        List<String> implementedTypes,
        String filePath,
        int startLine,
        int endLine,
        List<ParsedMethod> methods
) {
}