package com.codearchify.dto;

public record ParsedParameter(
        String name,
        String type,
        boolean varArgs
) {}
