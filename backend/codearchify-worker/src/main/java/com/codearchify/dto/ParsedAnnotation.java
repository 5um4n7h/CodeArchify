package com.codearchify.dto;

import java.util.Map;

public record ParsedAnnotation(String name, Map<String, String> attributes) {
}
