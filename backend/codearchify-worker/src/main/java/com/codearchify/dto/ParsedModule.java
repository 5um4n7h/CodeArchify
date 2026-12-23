package com.codearchify.dto;

import java.util.List;

public record ParsedModule(
        String moduleId,
        String name,
        String basePackage,
        String detection,
        String moduleType,
        List<String> packageNames,
        List<String> namedInterfaces,
        List<String> allowedDependencies,
        List<String> dependencies,
        List<String> dependencyIds,
        List<String> violations
) {
}

