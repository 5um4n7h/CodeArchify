package com.codearchify.service;

import com.codearchify.dto.GraphResponse;
import com.codearchify.dto.GraphResponse.GraphEdge;
import com.codearchify.dto.GraphResponse.GraphNode;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Locale;

@Service
public class ScanGraphQueryService {
    private final Neo4jClient neo4jClient;

    public ScanGraphQueryService(Neo4jClient neo4jClient) {
        this.neo4jClient = neo4jClient;
    }

    /**
     * Initial graph: project root and its packages.
     */
    public GraphResponse getInitialGraph(String projectId, String scanId) {
        Collection<Map<String, Object>> rows = neo4jClient.query("""
                        MATCH (project:Project {projectId: $projectId})
                              -[:HAS_SCAN]->
                              (scan:Scan {scanId: $scanId})
                        WHERE scan.status = 'COMPLETED'
                        OPTIONAL MATCH (scan)-[:HAS_PACKAGE]->(pkg:Package)
                        OPTIONAL MATCH (pkg)-[:CONTAINS]->(type:Type)
                        RETURN project.name AS projectName,
                               pkg.packageId AS packageId,
                               pkg.name AS packageName,
                               collect(DISTINCT type.imports) AS importedLists
                        """)
                .bind(projectId).to("projectId")
                .bind(scanId).to("scanId")
                .fetch()
                .all();

        if (rows.isEmpty()) {
            throw notFound("Completed scan not found for this project");
        }

        Map<String, GraphNode> packageNodes = new LinkedHashMap<>();
        List<GraphEdge> edges = new ArrayList<>();

        Map<String, Object> firstRow = rows.iterator().next();
        String rootId = "project:" + projectId;

        List<GraphNode> nodes = new ArrayList<>();
        nodes.add(new GraphNode(
                rootId,
                "Project: " + stringValue(firstRow.get("projectName")),
                "PROJECT",
                true,
                Map.of(
                        "kind", "PROJECT",
                        "name", stringValue(firstRow.get("projectName")
                        )
                )));

        Set<String> internalPackageNames = new LinkedHashSet<>();
        for (Map<String, Object> row : rows) {
            String packageName = stringValue(row.get("packageName"));
            if (packageName != null && !packageName.isBlank()) {
                internalPackageNames.add(packageName);
            }
        }

        for (Map<String, Object> row : rows) {
            String packageId = stringValue(row.get("packageId"));

            // A completed scan can contain zero packages.
            if (packageId == null) {
                continue;
            }

            String packageName = stringValue(row.get("packageName"));
            List<String> internalImports = internalImports(
                    row.get("importedLists"),
                    internalPackageNames,
                    packageName
            );
            Map<String, Object> metrics = getPackageMetrics(
                    projectId,
                    scanId,
                    packageId
            );

            Map<String, Object> metadata = new HashMap<>();
            metadata.put("kind", "PACKAGE");
            metadata.put("name", packageName);
            metadata.put("imports", internalImports);
            metadata.putAll(metrics);

            packageNodes.putIfAbsent(packageId, new GraphNode(
                    packageId,
                    packageName,
                    "PACKAGE",
                    false,
                    metadata
            ));

            edges.add(new GraphEdge(
                    rootId + "->" + packageId,
                    rootId,
                    packageId,
                    "HAS_PACKAGE"
            ));
        }

        nodes.addAll(packageNodes.values());
        return new GraphResponse(nodes, edges);
    }

    /**
     * Expands a PACKAGE to its types or a TYPE to its methods.
     */
    public GraphResponse getChildren(
            String projectId,
            String scanId,
            String kind,
            String nodeId
    ) {
        return switch (kind.toUpperCase(Locale.ROOT)) {
            case "PACKAGE" -> getPackageTypes(projectId, scanId, nodeId);
            case "TYPE" -> getTypeMethods(projectId, scanId, nodeId);
            default -> throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Expandable kinds are PACKAGE and TYPE"
            );
        };
    }

    private GraphResponse getPackageTypes(
            String projectId,
            String scanId,
            String packageId
    ) {
        Collection<Map<String, Object>> rows = neo4jClient.query("""
                        MATCH (project:Project {projectId: $projectId})
                              -[:HAS_SCAN]->
                              (scan:Scan {scanId: $scanId})
                        WHERE scan.status = 'COMPLETED'
                        MATCH (scan)-[:HAS_PACKAGE]->
                              (pkg:Package {packageId: $nodeId})
                        OPTIONAL MATCH (pkg)-[:CONTAINS]->(type:Type)
                        RETURN pkg.packageId AS parentId,
                               type.typeId AS childId,
                               type.name AS childName,
                               type.kind AS childKind,
                               type.imports AS imports
                        ORDER BY childName
                        """)
                .bind(projectId).to("projectId")
                .bind(scanId).to("scanId")
                .bind(packageId).to("nodeId")
                .fetch()
                .all();

        if (rows.isEmpty()) {
            throw notFound("Package not found in this scan");
        }

        List<GraphNode> nodes = new ArrayList<>();
        List<GraphEdge> edges = new ArrayList<>();

        for (Map<String, Object> row : rows) {
            String childId = stringValue(row.get("childId"));

            // The package exists, but may have no types.
            if (childId == null) {
                continue;
            }

            String parentId = stringValue(row.get("parentId"));
            String childName = stringValue(row.get("childName"));
            String childKind = stringValue(row.get("childKind"));

            List<String> imports = stringList(row.get("imports"));

            nodes.add(new GraphNode(
                    childId,
                    childKind == null
                            ? childName
                            : childName + " (" + childKind + ")",
                    "TYPE",
                    false,
                    Map.of(
                            "kind", "TYPE",
                            "typeKind", childKind == null ? "UNKNOWN" : childKind,
                            "name", childName,
                            "imports", imports
                    )
            ));

            edges.add(new GraphEdge(
                    parentId + "->" + childId,
                    parentId,
                    childId,
                    "CONTAINS"
            ));
        }

        return new GraphResponse(nodes, edges);
    }

    private GraphResponse getTypeMethods(
            String projectId,
            String scanId,
            String typeId
    ) {
        Collection<Map<String, Object>> rows = neo4jClient.query("""
                        MATCH (project:Project {projectId: $projectId})
                              -[:HAS_SCAN]->
                              (scan:Scan {scanId: $scanId})
                        WHERE scan.status = 'COMPLETED'
                        MATCH (scan)-[:HAS_PACKAGE]->(:Package)
                              -[:CONTAINS]->
                              (type:Type {typeId: $nodeId})
                        OPTIONAL MATCH (type)-[:DECLARES]->(method:Method)
                        RETURN type.typeId AS parentId,
                               method.methodId AS childId,
                               method.name AS childName,
                               method.kind AS childKind,
                               method.signature AS signature
                        ORDER BY childName, signature
                        """)
                .bind(projectId).to("projectId")
                .bind(scanId).to("scanId")
                .bind(typeId).to("nodeId")
                .fetch()
                .all();

        if (rows.isEmpty()) {
            throw notFound("Type not found in this scan");
        }

        List<GraphNode> nodes = new ArrayList<>();
        List<GraphEdge> edges = new ArrayList<>();

        for (Map<String, Object> row : rows) {
            String childId = stringValue(row.get("childId"));

            // The type exists, but may have no methods.
            if (childId == null) {
                continue;
            }

            String parentId = stringValue(row.get("parentId"));
            String name = stringValue(row.get("childName"));
            String kind = stringValue(row.get("childKind"));
            String signature = stringValue(row.get("signature"));

            String label = signature == null || signature.isBlank()
                    ? name
                    : signature;

            nodes.add(new GraphNode(
                    childId,
                    label,
                    "METHOD",
                    true,
                    Map.of(
                            "kind", "METHOD",
                            "methodKind", kind == null ? "METHOD" : kind,
                            "signature", label
                    )
            ));

            edges.add(new GraphEdge(
                    parentId + "->" + childId,
                    parentId,
                    childId,
                    kind == null ? "DECLARES" : kind
            ));
        }

        Collection<Map<String, Object>> relationRows = neo4jClient.query("""
                        MATCH (:Project {projectId: $projectId})
                              -[:HAS_SCAN]->(scan:Scan {scanId: $scanId})
                        WHERE scan.status = 'COMPLETED'
                        MATCH (scan)-[:HAS_PACKAGE]->(:Package)
                              -[:CONTAINS]->(type:Type {typeId: $nodeId})
                        WITH scan, type,
                             [name IN coalesce(type.extendedTypes, [])
                                 | {name: name, label: 'EXTENDS'}]
                             +
                             [name IN coalesce(type.implementedTypes, [])
                                 | {name: name, label: 'IMPLEMENTS'}]
                             AS relations
                        UNWIND relations AS relation
                        MATCH (scan)-[:HAS_PACKAGE]->(:Package)
                              -[:CONTAINS]->(related:Type)
                        WHERE related.qualifiedName = relation.name
                          AND related.typeId <> type.typeId
                        RETURN related.typeId AS relatedId,
                               related.name AS relatedName,
                               related.kind AS relatedKind,
                               related.qualifiedName AS qualifiedName,
                               related.imports AS imports,
                               relation.label AS relation
                        """)
                .bind(projectId).to("projectId")
                .bind(scanId).to("scanId")
                .bind(typeId).to("nodeId")
                .fetch()
                .all();

        String sourceTypeId = typeId;

        for (Map<String, Object> row : relationRows) {
            String relatedId = stringValue(row.get("relatedId"));
            String relatedName = stringValue(row.get("relatedName"));
            String relatedKind = stringValue(row.get("relatedKind"));
            String relation = stringValue(row.get("relation"));
            String qualifiedName = stringValue(row.get("qualifiedName"));
            List<String> imports = stringList(row.get("imports"));

            if (relatedId == null) {
                continue;
            }

            nodes.add(new GraphNode(
                    relatedId,
                    relatedName + " (" + relatedKind + ")",
                    "TYPE",
                    false,
                    Map.of(
                            "kind", "TYPE",
                            "typeKind", relatedKind == null ? "TYPE" : relatedKind,
                            "name", relatedName,
                            "qualifiedName", qualifiedName,
                            "imports", imports
                    )
            ));

            edges.add(new GraphEdge(
                    sourceTypeId + "->" + relatedId + ":" + relation,
                    sourceTypeId,
                    relatedId,
                    relation
            ));
        }

        return new GraphResponse(nodes, edges);
    }

    private String stringValue(Object value) {
        return value == null ? null : value.toString();
    }

    private ResponseStatusException notFound(String message) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, message);
    }

    private GraphResponse getMethodDetails(
            String projectId,
            String scanId,
            String methodId
    ) {
        Map<String, Object> row = neo4jClient.query("""
                        MATCH (project:Project {projectId: $projectId})
                              -[:HAS_SCAN]->
                              (scan:Scan {scanId: $scanId})
                        WHERE scan.status = 'COMPLETED'
                        MATCH (scan)-[:HAS_PACKAGE]->(:Package)
                              -[:CONTAINS]->(:Type)
                              -[:DECLARES]->
                              (method:Method {methodId: $nodeId})
                        RETURN method.methodId AS methodId,
                               method.kind AS methodKind,
                               method.parameterNames AS parameterNames,
                               method.parameterTypes AS parameterTypes,
                               method.returnType AS returnType
                        """)
                .bind(projectId).to("projectId")
                .bind(scanId).to("scanId")
                .bind(methodId).to("nodeId")
                .fetch()
                .one()
                .orElseThrow(() -> notFound("Method not found in this scan"));

        Object namesValue = row.get("parameterNames");
        Object typesValue = row.get("parameterTypes");

        List<?> names = namesValue instanceof List<?> list ? list : List.of();
        List<?> types = typesValue instanceof List<?> list ? list : List.of();

        List<GraphNode> nodes = new ArrayList<>();
        List<GraphEdge> edges = new ArrayList<>();

        int parameterCount = Math.max(names.size(), types.size());

        for (int i = 0; i < parameterCount; i++) {
            String name = i < names.size()
                    ? stringValue(names.get(i))
                    : "arg" + (i + 1);

            String type = i < types.size()
                    ? stringValue(types.get(i))
                    : "unknown";

            String parameterId = methodId + "::parameter::" + i;

            nodes.add(new GraphNode(
                    parameterId,
                    name + ": " + type,
                    "PARAMETER",
                    true,
                    Map.of()
            ));

            edges.add(new GraphEdge(
                    methodId + "->" + parameterId,
                    methodId,
                    parameterId,
                    "INPUT"
            ));
        }

        String methodKind = stringValue(row.get("methodKind"));
        String returnType = stringValue(row.get("returnType"));

        // Constructors do not have a return type. Ordinary void methods do.
        if (!"CONSTRUCTOR".equals(methodKind)
                && returnType != null
                && !returnType.isBlank()) {
            String returnId = methodId + "::return";

            nodes.add(new GraphNode(
                    returnId,
                    "returns: " + returnType,
                    "RETURN_TYPE",
                    true,
                    Map.of()
            ));

            edges.add(new GraphEdge(
                    methodId + "->" + returnId,
                    methodId,
                    returnId,
                    "OUTPUT"
            ));
        }

        return new GraphResponse(nodes, edges);
    }

    private List<String> stringList(Object value) {
        if (!(value instanceof Collection<?> values)) {
            return List.of();
        }

        List<String> result = new ArrayList<>();
        for (Object item : values) {
            if (item == null) {
                continue;
            }

            if (item instanceof Collection<?> nested) {
                for (Object nestedItem : nested) {
                    if (nestedItem != null) {
                        result.add(nestedItem.toString());
                    }
                }
            } else {
                result.add(item.toString());
            }
        }

        return result.stream().distinct().toList();
    }

    private List<String> internalImports(
            Object importedLists,
            Set<String> internalPackageNames,
            String sourcePackageName
    ) {
        List<String> imports = stringList(importedLists);
        LinkedHashSet<String> result = new LinkedHashSet<>();

        for (String importedName : imports) {
            if (sourcePackageName != null
                    && importedName.equals(sourcePackageName)) {
                continue;
            }

            boolean internal = internalPackageNames.stream().anyMatch(packageName ->
                    importedName.equals(packageName)
                            || importedName.startsWith(packageName + ".")
                            || packageName.startsWith(importedName.replace(".*", "") + ".")
            );

            if (internal) {
                result.add(importedName);
            }
        }

        return List.copyOf(result);
    }

    private Map<String, Object> getPackageMetrics(
            String projectId,
            String scanId,
            String packageId
    ) {
        Map<String, Object> metrics = new HashMap<>();
        metrics.put("typeCount", 0);
        metrics.put("methodCount", 0);
        metrics.put("sourceFileCount", 0);
        metrics.put("typeCounts", new HashMap<String, Integer>());

        Collection<Map<String, Object>> metricRows = neo4jClient.query("""
                        MATCH (:Project {projectId: $projectId})
                              -[:HAS_SCAN]->(scan:Scan {scanId: $scanId})
                              -[:HAS_PACKAGE]->(pkg:Package {packageId: $packageId})
                        OPTIONAL MATCH (pkg)-[:CONTAINS]->(type:Type)
                        WITH pkg,
                             count(DISTINCT type) AS typeCount,
                             count(DISTINCT type.filePath) AS sourceFileCount
                        OPTIONAL MATCH (pkg)-[:CONTAINS]->(:Type)
                              -[:DECLARES]->(method:Method)
                        RETURN typeCount,
                               sourceFileCount,
                               count(DISTINCT method) AS methodCount
                        """)
                .bind(projectId).to("projectId")
                .bind(scanId).to("scanId")
                .bind(packageId).to("packageId")
                .fetch()
                .all();

        if (!metricRows.isEmpty()) {
            Map<String, Object> row = metricRows.iterator().next();
            metrics.put("typeCount", intValue(row.get("typeCount")));
            metrics.put("methodCount", intValue(row.get("methodCount")));
            metrics.put("sourceFileCount", intValue(row.get("sourceFileCount")));
        }

        Collection<Map<String, Object>> kindRows = neo4jClient.query("""
                        MATCH (:Project {projectId: $projectId})
                              -[:HAS_SCAN]->(scan:Scan {scanId: $scanId})
                              -[:HAS_PACKAGE]->(pkg:Package {packageId: $packageId})
                              -[:CONTAINS]->(type:Type)
                        WHERE type.kind IS NOT NULL
                        RETURN type.kind AS typeKind,
                               count(DISTINCT type) AS typeCount
                        """)
                .bind(projectId).to("projectId")
                .bind(scanId).to("scanId")
                .bind(packageId).to("packageId")
                .fetch()
                .all();

        @SuppressWarnings("unchecked")
        Map<String, Integer> typeCounts =
                (Map<String, Integer>) metrics.get("typeCounts");

        for (Map<String, Object> row : kindRows) {
            String typeKind = stringValue(row.get("typeKind"));
            if (typeKind != null) {
                typeCounts.put(typeKind, intValue(row.get("typeCount")));
            }
        }

        return metrics;
    }

    private int intValue(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        return 0;
    }
}
