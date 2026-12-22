package com.codearchify.dto;

import java.util.List;

public record ParsedMethod(
        String name,
        String kind,
        String signature,
        String returnType,
        List<ParsedParameter> parameters,
        int startLine,
        int endLine,
        List<String> calls
) {}