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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
                RETURN project.name AS projectName,
                       pkg.packageId AS packageId,
                       pkg.name AS packageName
                ORDER BY packageName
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
                true
        ));

        for (Map<String, Object> row : rows) {
            String packageId = stringValue(row.get("packageId"));

            // A completed scan can contain zero packages.
            if (packageId == null) {
                continue;
            }

            String packageName = stringValue(row.get("packageName"));

            packageNodes.putIfAbsent(packageId, new GraphNode(
                    packageId,
                    packageName,
                    "PACKAGE",
                    false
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
                       type.kind AS childKind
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

            nodes.add(new GraphNode(
                    childId,
                    childKind == null
                            ? childName
                            : childName + " (" + childKind + ")",
                    "TYPE",
                    false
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
                    true
            ));

            edges.add(new GraphEdge(
                    parentId + "->" + childId,
                    parentId,
                    childId,
                    kind == null ? "DECLARES" : kind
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
}