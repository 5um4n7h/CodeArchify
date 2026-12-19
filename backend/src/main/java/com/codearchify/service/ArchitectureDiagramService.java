package com.codearchify.service;

import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.ArrayList;
import java.util.List;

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

        Map<String, PackageDiagramBuilder> packageData = new LinkedHashMap<>();

        for (Map<String, Object> row : rows) {
            String packageId = value(row, "packageId");
            String packageName = value(row, "packageName");

            if (packageId == null) {
                continue;
            }

            String packageNodeId = packageNodeIds.computeIfAbsent(
                    packageId, ignored -> "p" + packageNodeIds.size()
            );

            PackageDiagramBuilder packageDiagram = packageData.computeIfAbsent(
                    packageId,
                    ignored -> new PackageDiagramBuilder(packageId, packageName)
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

            packageDiagram.types.add(new TypeDiagram(typeId, typeName, typeKind));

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

        List<PackageDiagram> packages = packageData.values().stream()
                .map(pkg -> new PackageDiagram(
                        pkg.packageId,
                        pkg.packageName,
                        List.copyOf(pkg.types)
                ))
                .toList();

        return new DiagramResponse("flowchart", scanId, mermaid.toString(), packages);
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

    private static final class PackageDiagramBuilder {
        private final String packageId;
        private final String packageName;
        private final List<TypeDiagram> types = new ArrayList<>();

        private PackageDiagramBuilder(String packageId, String packageName) {
            this.packageId = packageId;
            this.packageName = packageName;
        }
    }

    public record TypeDiagram(String typeId, String name, String kind) {
    }

    public record PackageDiagram(
            String packageId,
            String packageName,
            List<TypeDiagram> types
    ) {
    }

    public record DiagramResponse(
            String diagramType,
            String scanId,
            String mermaid,
            List<PackageDiagram> packages
    ) {
    }
}