package com.codearchify.service;

import com.codearchify.config.Neo4jReadRetry;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Detects potentially unreachable (dead) methods that have no incoming CALLS edges.
 */
@Service
public class UnreachableCodeService {
    private final Neo4jClient neo4jClient;
    private final Neo4jReadRetry neo4jReadRetry;

    public UnreachableCodeService(Neo4jClient neo4jClient, Neo4jReadRetry neo4jReadRetry) {
        this.neo4jClient = neo4jClient;
        this.neo4jReadRetry = neo4jReadRetry;
    }

    public UnreachableCodeResponse getUnreachableCode(
            String projectId,
            String scanId
    ) {
        Collection<Map<String, Object>> scanRows = neo4jReadRetry.execute(() -> neo4jClient.query("""
                        MATCH (:Project {projectId: $projectId})
                              -[:HAS_SCAN]->(scan:Scan {scanId: $scanId})
                        WHERE scan.status = 'COMPLETED'
                        RETURN scan.scanId AS scanId
                        """)
                .bind(projectId).to("projectId")
                .bind(scanId).to("scanId")
                .fetch()
                .all());

        if (scanRows.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Completed scan not found for this project"
            );
        }

        Collection<Map<String, Object>> rows = neo4jReadRetry.execute(() -> neo4jClient.query("""
                        MATCH (:Project {projectId: $projectId})
                              -[:HAS_SCAN]->(scan:Scan {scanId: $scanId})
                              -[:HAS_PACKAGE]->(pkg:Package)
                              -[:CONTAINS]->(t:Type)
                              -[:DECLARES]->(m:Method)
                        WHERE NOT ()-[:CALLS]->(m)
                          AND coalesce(m.kind, 'METHOD') <> 'CONSTRUCTOR'
                          AND m.name <> 'main'
                          AND NOT (t.name ENDS WITH 'Controller' OR pkg.name ENDS WITH '.controller' OR pkg.name CONTAINS '.controller.')
                          AND NOT (t.name ENDS WITH 'Test' OR t.name ENDS WITH 'Tests')
                          AND NOT (m.name =~ '^(get|is)[A-Z].*' AND size(coalesce(m.parameterNames, [])) = 0)
                          AND NOT (m.name =~ '^set[A-Z].*' AND size(coalesce(m.parameterNames, [])) = 1)
                          AND (
                              NOT (
                                  coalesce(t.kind, '') = 'RECORD'
                                  OR pkg.name ENDS WITH '.dto'
                                  OR pkg.name CONTAINS '.dto.'
                                  OR t.name ENDS WITH 'Dto'
                                  OR t.name ENDS WITH 'DTO'
                                  OR t.name ENDS WITH 'Request'
                                  OR t.name ENDS WITH 'Response'
                              )
                              OR NOT EXISTS {
                                  MATCH (scan)-[:HAS_PACKAGE]->(:Package)-[:CONTAINS]->(otherType:Type)-[:DECLARES]->(otherMethod:Method)
                                  WHERE otherType.typeId <> t.typeId
                                    AND (
                                        otherMethod.returnType = t.name
                                        OR any(pt IN coalesce(otherMethod.parameterTypes, []) WHERE pt = t.name)
                                    )
                              }
                          )
                        RETURN pkg.name AS packageName,
                               t.name AS className,
                               m.name AS methodName,
                               m.signature AS signature,
                               m.startLine AS startLine,
                               m.endLine AS endLine
                        ORDER BY pkg.name, t.name, m.startLine, m.name
                        """)
                .bind(projectId).to("projectId")
                .bind(scanId).to("scanId")
                .fetch()
                .all());

        List<UnreachableMethod> items = rows.stream()
                .map(row -> new UnreachableMethod(
                        asString(row.get("packageName")),
                        asString(row.get("className")),
                        asString(row.get("methodName")),
                        asString(row.get("signature")),
                        asInt(row.get("startLine")),
                        asInt(row.get("endLine"))
                ))
                .toList();

        return new UnreachableCodeResponse(items.size(), items);
    }

    private String asString(Object value) {
        return value == null ? null : value.toString();
    }

    private Integer asInt(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        return null;
    }

    public record UnreachableMethod(
            String packageName,
            String className,
            String methodName,
            String signature,
            Integer startLine,
            Integer endLine
    ) {
    }

    public record UnreachableCodeResponse(
            int unreachableCount,
            List<UnreachableMethod> items
    ) {
    }
}
