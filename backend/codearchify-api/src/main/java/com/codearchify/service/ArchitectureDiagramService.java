package com.codearchify.service;

import com.codearchify.config.Neo4jReadRetry;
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
    private final Neo4jReadRetry neo4jReadRetry;

    public ArchitectureDiagramService(Neo4jClient neo4jClient, Neo4jReadRetry neo4jReadRetry) {
        this.neo4jClient = neo4jClient;
        this.neo4jReadRetry = neo4jReadRetry;
    }

    public DiagramResponse getArchitectureDiagram(
            String projectId,
            String scanId
    ) {
        var rows = neo4jReadRetry.execute(() -> neo4jClient.query("""
                                    MATCH (project:Project {projectId: $projectId})
                                          -[:HAS_SCAN]->
                                          (scan:Scan {scanId: $scanId})
                                    WHERE scan.status = 'COMPLETED'
                                    MATCH (scan)-[:HAS_PACKAGE]->(pkg:Package)
                                    OPTIONAL MATCH (pkg)-[:CONTAINS]->(type:Type)
                                    OPTIONAL MATCH (scan)-[:HAS_MODULE]->(module:Module)-[:CONTAINS]->(pkg)
                                    RETURN DISTINCT
                        project.name AS projectName,
                        scan.name AS scanName,
                        scan.parsedFileCount AS parsedFileCount,
                        pkg.packageId AS packageId,
                        pkg.name AS packageName,
                        module.moduleId AS moduleId,
                        module.name AS moduleName,
                        type.typeId AS typeId,
                        type.name AS typeName,
                        type.kind AS typeKind,
                        type.qualifiedName AS qualifiedName,
                        type.extendedTypes AS extendedTypes,
                        type.implementedTypes AS implementedTypes
                                    ORDER BY packageName, typeName
                        """)
                .bind(projectId).to("projectId")
                .bind(scanId).to("scanId")
                .fetch()
                .all());

        if (rows.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "No completed scan found for this project and scan ID"
            );
        }

        Map<String, Object> firstRow = rows.iterator().next();
        String projectName = value(firstRow, "projectName");
        String scanName = value(firstRow, "scanName");
        String parsedFileCount = value(firstRow, "parsedFileCount");

        // Generate Mermaid IDs ourselves; don't use source names as diagram IDs.
        Map<String, String> packageNodeIds = new LinkedHashMap<>();
        Map<String, String> packageLabels = new LinkedHashMap<>();
        Map<String, String> typeNodeIds = new LinkedHashMap<>();
        Map<String, String> typeNodeByQualifiedName = new LinkedHashMap<>();
        Map<String, String> typeLabels = new LinkedHashMap<>();
        Map<String, String> packageModuleIds = new LinkedHashMap<>();
        Map<String, String> moduleNodeIds = new LinkedHashMap<>();
        Map<String, String> moduleLabels = new LinkedHashMap<>();
        Map<String, List<String>> packageTypeIds = new LinkedHashMap<>();
        Set<String> edges = new LinkedHashSet<>();

        Map<String, PackageDiagramBuilder> packageData = new LinkedHashMap<>();
        List<Map<String, Object>> typeRows = new ArrayList<>();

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

            packageLabels.putIfAbsent(packageNodeId, packageName);
            packageTypeIds.computeIfAbsent(packageNodeId, ignored -> new ArrayList<>());
            String moduleId = value(row, "moduleId");
            if (moduleId != null) {
                String moduleNodeId = moduleNodeIds.computeIfAbsent(moduleId,
                        ignored -> "m" + moduleNodeIds.size());
                moduleLabels.putIfAbsent(moduleNodeId, value(row, "moduleName"));
                packageModuleIds.put(packageNodeId, moduleNodeId);
            }

            String typeId = value(row, "typeId");
            if (typeId == null) {
                continue;
            }

            String typeName = value(row, "typeName");
            String typeKind = value(row, "typeKind");
            String qualifiedName = value(row, "qualifiedName");
            String typeNodeId = typeNodeIds.computeIfAbsent(
                    typeId, ignored -> "t" + typeNodeIds.size()
            );

            String label = typeKind == null
                    ? typeName
                    : typeName + " (" + typeKind.toLowerCase() + ")";

            packageDiagram.types.add(new TypeDiagram(typeId, typeName, typeKind));
            if (qualifiedName != null && !qualifiedName.isBlank()) {
                typeNodeByQualifiedName.putIfAbsent(qualifiedName, typeNodeId);
            }

            if (!typeLabels.containsKey(typeNodeId)) {
                typeLabels.put(typeNodeId, label);
                packageTypeIds.get(packageNodeId).add(typeNodeId);
            }
            typeRows.add(row);
        }

        // Inheritance & implementation edges between types in the scan
        for (Map<String, Object> row : typeRows) {
            String sourceNodeId = typeNodeIds.get(value(row, "typeId"));
            if (sourceNodeId == null) {
                continue;
            }
            if (row.get("extendedTypes") instanceof List<?> extended) {
                for (Object target : extended) {
                    String targetNodeId = typeNodeByQualifiedName.get(String.valueOf(target));
                    if (targetNodeId != null && !targetNodeId.equals(sourceNodeId)) {
                        edges.add(sourceNodeId + " ==>|extends| " + targetNodeId);
                    }
                }
            }
            if (row.get("implementedTypes") instanceof List<?> implemented) {
                for (Object target : implemented) {
                    String targetNodeId = typeNodeByQualifiedName.get(String.valueOf(target));
                    if (targetNodeId != null && !targetNodeId.equals(sourceNodeId)) {
                        edges.add(sourceNodeId + " -.->|implements| " + targetNodeId);
                    }
                }
            }
        }

        // Package dependency edges
        var pkgDepRows = neo4jReadRetry.execute(() -> neo4jClient.query("""
                        MATCH (:Scan {scanId: $scanId})-[:HAS_PACKAGE]->(src:Package)
                              -[r:DEPENDS_ON]->(dst:Package)
                        RETURN src.packageId AS srcId,
                               dst.packageId AS dstId,
                               coalesce(r.importCount, 1) AS importCount
                        """)
                .bind(scanId).to("scanId")
                .fetch()
                .all());

        for (Map<String, Object> dep : pkgDepRows) {
            String srcNodeId = packageNodeIds.get(value(dep, "srcId"));
            String dstNodeId = packageNodeIds.get(value(dep, "dstId"));
            if (srcNodeId != null && dstNodeId != null && !srcNodeId.equals(dstNodeId)) {
                String count = value(dep, "importCount");
                edges.add(srcNodeId + " -.->|" + count + " imports| " + dstNodeId);
            }
        }

        var moduleDepRows = neo4jReadRetry.execute(() -> neo4jClient.query("""
                        MATCH (:Scan {scanId: $scanId})-[:HAS_MODULE]->(src:Module)
                              -[:DEPENDS_ON_MODULE]->(dst:Module)
                        RETURN src.moduleId AS srcId, dst.moduleId AS dstId
                        """)
                .bind(scanId).to("scanId")
                .fetch()
                .all());
        for (Map<String, Object> dep : moduleDepRows) {
            String srcNodeId = moduleNodeIds.get(value(dep, "srcId"));
            String dstNodeId = moduleNodeIds.get(value(dep, "dstId"));
            if (srcNodeId != null && dstNodeId != null && !srcNodeId.equals(dstNodeId)) {
                edges.add(srcNodeId + " -.->|depends on| " + dstNodeId);
            }
        }

        StringBuilder mermaid = new StringBuilder();
        mermaid.append("%% Project: ").append(projectName).append("\n");
        if (scanName != null) {
            mermaid.append("%% Scan: ").append(scanName).append("\n");
        }
        if (parsedFileCount != null) {
            mermaid.append("%% Parsed Java Files: ").append(parsedFileCount).append("\n");
        }
        mermaid.append("%%{init: {'theme': 'base', 'themeVariables': {'fontFamily': 'Inter, system-ui, sans-serif', 'fontSize': '14px', 'lineColor': '#64748b'}, 'flowchart': {'curve': 'basis', 'rankSpacing': 90, 'nodeSpacing': 35}}}%%\n");
        mermaid.append("flowchart LR\n");
        mermaid.append("  classDef projectNode fill:#4338ca,stroke:#312e81,stroke-width:2px,color:#ffffff,font-weight:bold,rx:8,ry:8;\n");
        mermaid.append("  classDef moduleNode fill:#ffedd5,stroke:#fdba74,stroke-width:2px,color:#7c2d12,font-weight:bold,rx:8,ry:8;\n");
        mermaid.append("  classDef packageNode fill:#eff6ff,stroke:#3b82f6,stroke-width:2px,color:#1e3a8a,font-weight:bold,rx:6,ry:6;\n");
        mermaid.append("  classDef classNode fill:#ecfdf5,stroke:#10b981,stroke-width:1.5px,color:#065f46,rx:6,ry:6;\n");
        mermaid.append("  classDef interfaceNode fill:#f5f3ff,stroke:#8b5cf6,stroke-width:1.5px,color:#5b21b6,rx:6,ry:6;\n");
        mermaid.append("  classDef enumNode fill:#fffbeb,stroke:#f59e0b,stroke-width:1.5px,color:#92400e,rx:6,ry:6;\n");
        mermaid.append("  classDef recordNode fill:#ecfeff,stroke:#06b6d4,stroke-width:1.5px,color:#155e75,rx:6,ry:6;\n");
        mermaid.append("  classDef typeNode fill:#f8fafc,stroke:#64748b,stroke-width:1.5px,color:#1e293b,rx:6,ry:6;\n");

        String rootId = "project";
        mermaid.append("  ")
                .append(rootId)
                .append("[\"")
                .append(escapeLabel("Project: " + projectName))
                .append("\"]:::projectNode\n");

        moduleLabels.forEach((moduleNodeId, moduleLabel) -> {
            mermaid.append("  ").append(moduleNodeId).append("[\"")
                    .append(escapeLabel("Module: " + moduleLabel)).append("\"]:::moduleNode\n");
            mermaid.append("  ").append(rootId).append(" -->|HAS_MODULE| ")
                    .append(moduleNodeId).append("\n");
        });

        packageLabels.forEach((pkgNodeId, pkgLabel) -> {
            mermaid.append("  ")
                    .append(pkgNodeId)
                    .append("[\"")
                    .append(escapeLabel(pkgLabel))
                    .append("\"]:::packageNode\n");
            String parentNodeId = packageModuleIds.getOrDefault(pkgNodeId, rootId);
            String relationship = parentNodeId.equals(rootId) ? "HAS_PACKAGE" : "CONTAINS";
            mermaid.append("  ")
                    .append(parentNodeId)
                    .append(" -->|").append(relationship).append("| ")
                    .append(pkgNodeId)
                    .append("\n");

            for (String typeNodeId : packageTypeIds.getOrDefault(pkgNodeId, List.of())) {
                String typeLabel = typeLabels.get(typeNodeId);
                String typeClass = resolveTypeClass(typeLabel);
                mermaid.append("  ")
                        .append(typeNodeId)
                        .append("[\"")
                        .append(escapeLabel(typeLabel))
                        .append("\"]:::")
                        .append(typeClass)
                        .append("\n");
                mermaid.append("  ")
                        .append(pkgNodeId)
                        .append(" -->|CONTAINS| ")
                        .append(typeNodeId)
                        .append("\n");
            }
        });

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

    private String resolveTypeClass(String typeLabel) {
        if (typeLabel == null) {
            return "typeNode";
        }
        if (typeLabel.endsWith("(interface)")) {
            return "interfaceNode";
        }
        if (typeLabel.endsWith("(enum)")) {
            return "enumNode";
        }
        if (typeLabel.endsWith("(record)")) {
            return "recordNode";
        }
        if (typeLabel.endsWith("(class)")) {
            return "classNode";
        }
        return "typeNode";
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