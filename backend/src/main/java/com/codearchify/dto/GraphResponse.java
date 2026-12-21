package com.codearchify.dto;

import java.util.List;
import java.util.Map;

public record GraphResponse(
        List<GraphNode> nodes,
        List<GraphEdge> edges
) {
    public record GraphNode(
            String id,
            String label,
            String kind,
            boolean expanded,
            Map<String, Object> metadata
    ) {}

    public record GraphEdge(
            String id,
            String source,
            String target,
            String label
    ) {}
}