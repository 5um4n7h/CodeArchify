package com.codearchify.dto;

import java.util.List;

public record ParsedType(
        String packageName,
        String qualifiedName,
        String name,
        String kind,
        String filePath,
        int startLine,
        int endLine,
        List<ParsedMethod> methods
) {}