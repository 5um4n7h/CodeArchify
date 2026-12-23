package com.codearchify.dto;

import java.util.List;

public record ParsedType(
        String packageName,
        String qualifiedName,
        String name,
        String kind,
        List<String> annotations,
        List<String> extendedTypes,
        List<String> implementedTypes,
        List<String> imports,
        List<String> injectedTypes,
        String filePath,
        int startLine,
        int endLine,
        List<ParsedMethod> methods
) {
}