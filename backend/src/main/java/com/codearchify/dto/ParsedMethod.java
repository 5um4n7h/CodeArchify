package com.codearchify.dto;

public record ParsedMethod(
        String name,
        String kind,
        String signature,
        String returnType,
        int startLine,
        int endLine
) {}