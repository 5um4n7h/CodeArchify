package com.codearchify.service;

import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

@Service
public class ArchitectureDiagramService {
    private final Neo4jClient neo4jClient;

    public ArchitectureDiagramService(Neo4jClient neo4jClient) {
        this.neo4jClient = neo4jClient;
    }

    public DiagramResponse getArchitectureDiagram(String projectId, String scanId) {
        var rows = neo4jClient.query("""
                                    MATCH (project:Project {projectId: $projectId})
                                          -[:HAS_SCAN]->
                                          (scan:Scan {scanId: $scanId})
                                    WHERE scan.status = 'COMPLETED'
                                    MATCH (scan)-[:HAS_PACKAGE]->(pkg:Package)
                                    OPTIONAL MATCH (pkg)-[:CONTAINS]->(type:Type)
                                    RETURN DISTINCT
                        project.name AS projectName,
                        pkg.packageId AS packageId,
                        pkg.name AS packageName,
                        type.typeId AS typeId,
                        type.name AS typeName,
                        type.kind AS typeKind
                                    ORDER BY packageName, typeName
                        """)
                .bind(projectId).to("projectId")
                .bind(scanId).to("scanId")
                .fetch()
                .all();

        if (rows.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "No completed scan found for this project and scan ID"
            );
        }

        String projectName = value(rows.iterator().next(), "projectName");
        String rootId = "project";

        // Generate Mermaid IDs ourselves; don't use source names as diagram IDs.
        Map<String, String> packageNodeIds = new LinkedHashMap<>();
        Map<String, String> packageLabels = new LinkedHashMap<>();
        Map<String, String> typeNodeIds = new LinkedHashMap<>();
        Map<String, String> typeLabels = new LinkedHashMap<>();
        Set<String> edges = new LinkedHashSet<>();

        for (Map<String, Object> row : rows) {
            String packageId = value(row, "packageId");
            String packageName = value(row, "packageName");

            if (packageId == null) {
                continue;
            }

            String packageNodeId = packageNodeIds.computeIfAbsent(
                    packageId, ignored -> "p" + packageNodeIds.size()
            );

            edges.add(rootId + " --> " + packageNodeId);
            packageLabels.putIfAbsent(packageNodeId, packageName);

            String typeId = value(row, "typeId");
            if (typeId == null) {
                continue;
            }

            String typeName = value(row, "typeName");
            String typeKind = value(row, "typeKind");
            String typeNodeId = typeNodeIds.computeIfAbsent(
                    typeId, ignored -> "t" + typeNodeIds.size()
            );

            String label = typeKind == null
                    ? typeName
                    : typeName + " (" + typeKind.toLowerCase() + ")";

            typeLabels.putIfAbsent(typeNodeId, label);
            edges.add(packageNodeId + " --> " + typeNodeId);
        }

        StringBuilder mermaid = new StringBuilder("flowchart TB\n");

        mermaid.append("  ")
                .append(rootId)
                .append("[\"")
                .append(escapeLabel("Project: " + projectName))
                .append("\"]\n");

        packageLabels.forEach((id, label) ->
                mermaid.append("  ")
                        .append(id)
                        .append("[\"").append(escapeLabel(label)).append("\"]\n"));

        typeLabels.forEach((id, label) ->
                mermaid.append("  ")
                        .append(id)
                        .append("[\"").append(escapeLabel(label)).append("\"]\n"));
        // Add invisible package-layout links here
        var packageIds = new java.util.ArrayList<>(packageNodeIds.values());

        for (int i = 0; i < packageIds.size() - 1; i++) {
            mermaid.append("  ")
                    .append(packageIds.get(i))
                    .append(" ~~~ ")
                    .append(packageIds.get(i + 1))
                    .append("\n");
        }

        edges.forEach(edge ->
                mermaid.append("  ").append(edge).append("\n"));

        return new DiagramResponse("flowchart", scanId, mermaid.toString());
    }

    private String value(Map<String, Object> row, String key) {
        Object value = row.get(key);
        return value == null ? null : value.toString();
    }

    private String escapeLabel(String label) {
        if (label == null) {
            return "";
        }

        return label
                .replace("&", "&amp;")
                .replace("\"", "#quot;")
                .replace("\r", " ")
                .replace("\n", " ");
    }

    public record DiagramResponse(
            String diagramType,
            String scanId,
            String mermaid
    ) {
    }
}