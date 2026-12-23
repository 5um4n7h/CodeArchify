package com.codearchify.service;

import com.codearchify.config.Neo4jReadRetry;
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
    private final Neo4jReadRetry neo4jReadRetry;

    public ScanGraphQueryService(Neo4jClient neo4jClient, Neo4jReadRetry neo4jReadRetry) {
        this.neo4jClient = neo4jClient;
        this.neo4jReadRetry = neo4jReadRetry;
    }

    /**
     * Initial graph: project root and its packages.
     */
    public GraphResponse getInitialGraph(String projectId, String scanId) {
        Collection<Map<String, Object>> moduleRows = neo4jReadRetry.execute(() -> neo4jClient.query("""
                        MATCH (project:Project {projectId: $projectId})-[:HAS_SCAN]->(scan:Scan {scanId: $scanId})
                        WHERE scan.status = 'COMPLETED'
                        OPTIONAL MATCH (scan)-[:HAS_MODULE]->(module:Module)
                        OPTIONAL MATCH (module)-[:DEPENDS_ON_MODULE]->(dependency:Module)
                        RETURN project.name AS projectName,
                               module.moduleId AS moduleId,
                               module.name AS moduleName,
                               module.basePackage AS basePackage,
                               module.detection AS detection,
                               module.moduleType AS moduleType,
                               module.namedInterfaces AS namedInterfaces,
                               module.allowedDependencies AS allowedDependencies,
                               module.dependencies AS dependencies,
                               module.violations AS violations,
                               module.packageNames AS packageNames,
                               collect(DISTINCT dependency.moduleId) AS dependencyIds
                        """)
                .bind(projectId).to("projectId")
                .bind(scanId).to("scanId")
                .fetch()
                .all());

        if (moduleRows.stream().anyMatch(row -> stringValue(row.get("moduleId")) != null)) {
            Map<String, Object> firstRow = moduleRows.iterator().next();
            String rootId = "project:" + projectId;
            List<GraphNode> nodes = new ArrayList<>();
            List<GraphEdge> edges = new ArrayList<>();
            nodes.add(new GraphNode(rootId, "Project: " + stringValue(firstRow.get("projectName")),
                    "PROJECT", true, Map.of("kind", "PROJECT", "name", stringValue(firstRow.get("projectName")))));
            Set<String> emittedModules = new LinkedHashSet<>();
            Set<String> emittedEdges = new LinkedHashSet<>();
            for (Map<String, Object> row : moduleRows) {
                String moduleId = stringValue(row.get("moduleId"));
                if (moduleId == null) continue;
                if (emittedModules.add(moduleId)) {
                    List<String> packageNames = stringList(row.get("packageNames"));
                    nodes.add(new GraphNode(moduleId, stringValue(row.get("moduleName")), "MODULE", false,
                            Map.of("kind", "MODULE",
                                    "name", stringValue(row.get("moduleName")),
                                    "qualifiedName", stringValue(row.get("basePackage")),
                                    "detection", stringValue(row.get("detection")),
                                    "moduleType", stringValue(row.get("moduleType")),
                                    "namedInterfaces", stringList(row.get("namedInterfaces")),
                                    "allowedDependencies", stringList(row.get("allowedDependencies")),
                                    "dependencies", stringList(row.get("dependencies")),
                                    "violations", stringList(row.get("violations")),
                                    "packageCount", packageNames.size())));
                    edges.add(new GraphEdge(rootId + "->" + moduleId, rootId, moduleId, "HAS_MODULE"));
                }
                for (String dependencyId : stringList(row.get("dependencyIds"))) {
                    String edgeId = moduleId + "->" + dependencyId + ":DEPENDS_ON_MODULE";
                    if (emittedEdges.add(edgeId)) {
                        edges.add(new GraphEdge(edgeId, moduleId, dependencyId, "DEPENDS_ON"));
                    }
                }
            }
            return new GraphResponse(nodes, edges);
        }

        Collection<Map<String, Object>> rows = neo4jReadRetry.execute(() -> neo4jClient.query("""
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
                .all());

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
            case "MODULE" -> getModulePackages(projectId, scanId, nodeId);
            case "PACKAGE" -> getPackageTypes(projectId, scanId, nodeId);
            case "TYPE" -> getTypeMethods(projectId, scanId, nodeId);
            default -> throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Expandable kinds are MODULE, PACKAGE and TYPE"
            );
        };
    }

    private GraphResponse getModulePackages(String projectId, String scanId, String moduleId) {
        Collection<Map<String, Object>> rows = neo4jReadRetry.execute(() -> neo4jClient.query("""
                        MATCH (project:Project {projectId: $projectId})-[:HAS_SCAN]->(scan:Scan {scanId: $scanId})
                        WHERE scan.status = 'COMPLETED'
                        MATCH (scan)-[:HAS_MODULE]->(module:Module {moduleId: $nodeId})
                        OPTIONAL MATCH (module)-[:CONTAINS]->(pkg:Package)
                        OPTIONAL MATCH (pkg)-[:CONTAINS]->(type:Type)
                        RETURN module.moduleId AS moduleId,
                               pkg.packageId AS packageId,
                               pkg.name AS packageName,
                               count(DISTINCT type) AS typeCount
                        ORDER BY packageName
                        """)
                .bind(projectId).to("projectId")
                .bind(scanId).to("scanId")
                .bind(moduleId).to("nodeId")
                .fetch()
                .all());
        if (rows.isEmpty()) throw notFound("Module not found in this scan");
        List<GraphNode> nodes = new ArrayList<>();
        List<GraphEdge> edges = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            String packageId = stringValue(row.get("packageId"));
            if (packageId == null) continue;
            String packageName = stringValue(row.get("packageName"));
            nodes.add(new GraphNode(packageId, packageName, "PACKAGE", false,
                    Map.of("kind", "PACKAGE", "name", packageName, "typeCount", row.get("typeCount"))));
            edges.add(new GraphEdge(moduleId + "->" + packageId, moduleId, packageId, "CONTAINS"));
        }
        return new GraphResponse(nodes, edges);
    }

    private GraphResponse getPackageTypes(
            String projectId,
            String scanId,
            String packageId
    ) {
        Collection<Map<String, Object>> rows = neo4jReadRetry.execute(() -> neo4jClient.query("""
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
                .all());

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
        Collection<Map<String, Object>> rows = neo4jReadRetry.execute(() -> neo4jClient.query("""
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
                .all());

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

        Collection<Map<String, Object>> relationRows = neo4jReadRetry.execute(() -> neo4jClient.query("""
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
                .all());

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

        Collection<Map<String, Object>> metricRows = neo4jReadRetry.execute(() -> neo4jClient.query("""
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
                .all());

        if (!metricRows.isEmpty()) {
            Map<String, Object> row = metricRows.iterator().next();
            metrics.put("typeCount", intValue(row.get("typeCount")));
            metrics.put("methodCount", intValue(row.get("methodCount")));
            metrics.put("sourceFileCount", intValue(row.get("sourceFileCount")));
        }

        Collection<Map<String, Object>> kindRows = neo4jReadRetry.execute(() -> neo4jClient.query("""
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
                .all());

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

    public ImpactResponse getImpact(
            String projectId,
            String scanId,
            String kind,
            String nodeId
    ) {
        if (!"TYPE".equalsIgnoreCase(kind)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Impact analysis is supported for TYPE"
            );
        }
        return getTypeImpact(projectId, scanId, nodeId);
    }

    private ImpactResponse getTypeImpact(
            String projectId,
            String scanId,
            String typeId
    ) {
        Collection<Map<String, Object>> targetRows = neo4jReadRetry.execute(() -> neo4jClient.query("""
                        MATCH (:Project {projectId: $projectId})
                              -[:HAS_SCAN]->(scan:Scan {scanId: $scanId})
                              -[:HAS_PACKAGE]->(:Package)
                              -[:CONTAINS]->(target:Type {typeId: $nodeId})
                        WHERE scan.status = 'COMPLETED'
                        RETURN target.qualifiedName AS qualifiedName
                        """)
                .bind(projectId).to("projectId")
                .bind(scanId).to("scanId")
                .bind(typeId).to("nodeId")
                .fetch()
                .all());

        if (targetRows.isEmpty()) {
            throw notFound("Type not found in this scan");
        }

        String qualifiedName = stringValue(targetRows.iterator().next().get("qualifiedName"));
        if (qualifiedName == null || qualifiedName.isBlank()) {
            return new ImpactResponse(0, 0, "LOW", List.of());
        }

        Collection<Map<String, Object>> directRows = neo4jReadRetry.execute(() -> neo4jClient.query("""
                        MATCH (:Project {projectId: $projectId})
                              -[:HAS_SCAN]->(scan:Scan {scanId: $scanId})
                              -[:HAS_PACKAGE]->(:Package)
                              -[:CONTAINS]->(other:Type)
                        WHERE scan.status = 'COMPLETED'
                          AND other.typeId <> $nodeId
                          AND (
                              $qname IN coalesce(other.extendedTypes, [])
                              OR $qname IN coalesce(other.implementedTypes, [])
                              OR $qname IN coalesce(other.injectedTypes, [])
                              OR $qname IN coalesce(other.imports, [])
                          )
                        RETURN other.typeId AS id,
                               other.name AS name,
                               other.kind AS kind,
                               other.qualifiedName AS qualifiedName,
                               CASE
                                   WHEN $qname IN coalesce(other.extendedTypes, []) THEN 'EXTENDS'
                                   WHEN $qname IN coalesce(other.implementedTypes, []) THEN 'IMPLEMENTS'
                                   WHEN $qname IN coalesce(other.injectedTypes, []) THEN 'INJECTS'
                                   ELSE 'IMPORTS'
                               END AS relation
                        ORDER BY name
                        """)
                .bind(projectId).to("projectId")
                .bind(scanId).to("scanId")
                .bind(typeId).to("nodeId")
                .bind(qualifiedName).to("qname")
                .fetch()
                .all());

        List<ImpactItem> directImpacts = new ArrayList<>();
        List<String> directQualifiedNames = new ArrayList<>();
        Set<String> directIds = new LinkedHashSet<>();

        for (Map<String, Object> row : directRows) {
            String id = stringValue(row.get("id"));
            if (id == null || !directIds.add(id)) {
                continue;
            }
            directImpacts.add(new ImpactItem(
                    id,
                    stringValue(row.get("name")),
                    stringValue(row.get("kind")),
                    stringValue(row.get("relation"))
            ));
            String qname = stringValue(row.get("qualifiedName"));
            if (qname != null && !qname.isBlank()) {
                directQualifiedNames.add(qname);
            }
        }

        int indirectCount = 0;
        if (!directQualifiedNames.isEmpty()) {
            Collection<Map<String, Object>> indirectRows = neo4jReadRetry.execute(() -> neo4jClient.query("""
                            MATCH (:Project {projectId: $projectId})
                                  -[:HAS_SCAN]->(scan:Scan {scanId: $scanId})
                                  -[:HAS_PACKAGE]->(:Package)
                                  -[:CONTAINS]->(indirect:Type)
                            WHERE scan.status = 'COMPLETED'
                              AND indirect.typeId <> $nodeId
                              AND NOT indirect.typeId IN $directIds
                              AND any(dq IN $directQnames WHERE
                                  dq IN coalesce(indirect.extendedTypes, [])
                                  OR dq IN coalesce(indirect.implementedTypes, [])
                                  OR dq IN coalesce(indirect.injectedTypes, [])
                                  OR dq IN coalesce(indirect.imports, [])
                              )
                            RETURN count(DISTINCT indirect) AS indirectCount
                            """)
                    .bind(projectId).to("projectId")
                    .bind(scanId).to("scanId")
                    .bind(typeId).to("nodeId")
                    .bind(new ArrayList<>(directIds)).to("directIds")
                    .bind(directQualifiedNames).to("directQnames")
                    .fetch()
                    .all());

            if (!indirectRows.isEmpty()) {
                indirectCount = intValue(indirectRows.iterator().next().get("indirectCount"));
            }
        }

        int maxDirectInScan = getMaxDirectImpactInScan(projectId, scanId);

        return new ImpactResponse(
                directImpacts.size(),
                indirectCount,
                dynamicRiskLevel(directImpacts.size(), indirectCount, maxDirectInScan),
                List.copyOf(directImpacts)
        );
    }

    private int getMaxDirectImpactInScan(String projectId, String scanId) {
        Collection<Map<String, Object>> rows = neo4jReadRetry.execute(() -> neo4jClient.query("""
                        MATCH (:Project {projectId: $projectId})
                              -[:HAS_SCAN]->(scan:Scan {scanId: $scanId})
                              -[:HAS_PACKAGE]->(:Package)
                              -[:CONTAINS]->(target:Type)
                        WHERE scan.status = 'COMPLETED'
                        OPTIONAL MATCH (scan)-[:HAS_PACKAGE]->(:Package)
                                       -[:CONTAINS]->(other:Type)
                        WHERE other.typeId <> target.typeId
                          AND (
                              target.qualifiedName IN coalesce(other.extendedTypes, [])
                              OR target.qualifiedName IN coalesce(other.implementedTypes, [])
                              OR target.qualifiedName IN coalesce(other.injectedTypes, [])
                              OR target.qualifiedName IN coalesce(other.imports, [])
                          )
                        WITH target, count(DISTINCT other) AS directCount
                        RETURN coalesce(max(directCount), 0) AS maxDirect
                        """)
                .bind(projectId).to("projectId")
                .bind(scanId).to("scanId")
                .fetch()
                .all());

        return rows.isEmpty()
                ? 0
                : intValue(rows.iterator().next().get("maxDirect"));
    }

    private String dynamicRiskLevel(int directCount, int indirectCount, int maxDirectInScan) {
        int total = directCount + indirectCount;
        if (total == 0 || maxDirectInScan == 0) {
            return "LOW";
        }
        double ratio = (double) directCount / maxDirectInScan;
        if (ratio >= 0.7) {
            return "HIGH";
        }
        if (ratio >= 0.35 || indirectCount >= maxDirectInScan) {
            return "MEDIUM";
        }
        return "LOW";
    }

    public record ImpactItem(String id, String name, String kind, String relation) {
    }

    public record ImpactResponse(
            int directCount,
            int indirectCount,
            String riskLevel,
            List<ImpactItem> directImpacts
    ) {
    }

    public CallHierarchyResponse getMethodCallHierarchy(
            String projectId,
            String scanId,
            String methodId
    ) {
        Collection<Map<String, Object>> methodRows = neo4jReadRetry.execute(() -> neo4jClient.query("""
                        MATCH (:Project {projectId: $projectId})
                              -[:HAS_SCAN]->(scan:Scan {scanId: $scanId})
                        WHERE scan.status = 'COMPLETED'
                        MATCH (scan)-[:HAS_PACKAGE]->(:Package)
                              -[:CONTAINS]->(:Type)
                              -[:DECLARES]->(m:Method {methodId: $nodeId})
                        RETURN m.methodId AS methodId
                        """)
                .bind(projectId).to("projectId")
                .bind(scanId).to("scanId")
                .bind(methodId).to("nodeId")
                .fetch()
                .all());

        if (methodRows.isEmpty()) {
            throw notFound("Method not found in this scan");
        }

        Collection<Map<String, Object>> forwardRows = neo4jReadRetry.execute(() -> neo4jClient.query("""
                        MATCH (m:Method {methodId: $nodeId})-[:CALLS]->(callee:Method)
                              <-[:DECLARES]-(t:Type)
                        RETURN DISTINCT callee.methodId AS methodId,
                               callee.name AS methodName,
                               callee.signature AS signature,
                               t.name AS typeName
                        ORDER BY typeName, methodName
                        """)
                .bind(methodId).to("nodeId")
                .fetch()
                .all());

        Collection<Map<String, Object>> reverseRows = neo4jReadRetry.execute(() -> neo4jClient.query("""
                        MATCH (caller:Method)-[:CALLS]->(m:Method {methodId: $nodeId})
                        MATCH (t:Type)-[:DECLARES]->(caller)
                        RETURN DISTINCT caller.methodId AS methodId,
                               caller.name AS methodName,
                               caller.signature AS signature,
                               t.name AS typeName
                        ORDER BY typeName, methodName
                        """)
                .bind(methodId).to("nodeId")
                .fetch()
                .all());

        return new CallHierarchyResponse(
                toCallItems(forwardRows),
                toCallItems(reverseRows)
        );
    }

    private List<CallItem> toCallItems(Collection<Map<String, Object>> rows) {
        List<CallItem> items = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            items.add(new CallItem(
                    stringValue(row.get("methodId")),
                    stringValue(row.get("methodName")),
                    stringValue(row.get("typeName")),
                    stringValue(row.get("signature"))
            ));
        }
        return List.copyOf(items);
    }

    public record CallItem(
            String methodId,
            String methodName,
            String typeName,
            String signature
    ) {
    }

    public record CallHierarchyResponse(
            List<CallItem> calls,
            List<CallItem> calledBy
    ) {
    }
}
