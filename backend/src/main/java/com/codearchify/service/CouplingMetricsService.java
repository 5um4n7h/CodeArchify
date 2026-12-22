package com.codearchify.service;

import com.codearchify.config.Neo4jReadRetry;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.Collection;
import java.util.Map;

/**
 * Computes Afferent Coupling (Ca), Efferent Coupling (Ce), and Instability (I = Ce / (Ca + Ce))
 * for a Package or Type node within a completed scan.
 */
@Service
public class CouplingMetricsService {
    private final Neo4jClient neo4jClient;
    private final Neo4jReadRetry neo4jReadRetry;

    public CouplingMetricsService(Neo4jClient neo4jClient, Neo4jReadRetry neo4jReadRetry) {
        this.neo4jClient = neo4jClient;
        this.neo4jReadRetry = neo4jReadRetry;
    }

    public CouplingMetricsResponse getCouplingMetrics(
            String projectId,
            String scanId,
            String nodeKind,
            String nodeId
    ) {
        String normalizedKind = nodeKind == null ? "" : nodeKind.trim().toUpperCase();

        Collection<Map<String, Object>> rows;
        if ("PACKAGE".equals(normalizedKind)) {
            rows = neo4jReadRetry.execute(() -> neo4jClient.query("""
                            MATCH (:Project {projectId: $projectId})
                                  -[:HAS_SCAN]->(:Scan {scanId: $scanId, status: 'COMPLETED'})
                                  -[:HAS_PACKAGE]->(p:Package {packageId: $nodeId})
                            OPTIONAL MATCH (inPkg:Package)-[:DEPENDS_ON]->(p)
                            WITH p, count(DISTINCT inPkg) AS ca
                            OPTIONAL MATCH (p)-[:DEPENDS_ON]->(outPkg:Package)
                            RETURN ca, count(DISTINCT outPkg) AS ce
                            """)
                    .bind(projectId).to("projectId")
                    .bind(scanId).to("scanId")
                    .bind(nodeId).to("nodeId")
                    .fetch()
                    .all());
        } else if ("TYPE".equals(normalizedKind)) {
            rows = neo4jReadRetry.execute(() -> neo4jClient.query("""
                            MATCH (:Project {projectId: $projectId})
                                  -[:HAS_SCAN]->(:Scan {scanId: $scanId, status: 'COMPLETED'})
                                  -[:HAS_PACKAGE]->(:Package)
                                  -[:CONTAINS]->(t:Type {typeId: $nodeId})
                            OPTIONAL MATCH (inType:Type)-[:DECLARES]->(:Method)-[:CALLS]->(:Method)<-[:DECLARES]-(t)
                            WHERE inType.typeId <> t.typeId
                            WITH t, count(DISTINCT inType) AS ca
                            OPTIONAL MATCH (t)-[:DECLARES]->(:Method)-[:CALLS]->(:Method)<-[:DECLARES]-(outType:Type)
                            WHERE outType.typeId <> t.typeId
                            RETURN ca, count(DISTINCT outType) AS ce
                            """)
                    .bind(projectId).to("projectId")
                    .bind(scanId).to("scanId")
                    .bind(nodeId).to("nodeId")
                    .fetch()
                    .all());
        } else {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Coupling metrics are only supported for PACKAGE or TYPE nodes"
            );
        }

        if (rows.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Node not found in completed scan"
            );
        }

        Map<String, Object> row = rows.iterator().next();
        int ca = asInt(row.get("ca"));
        int ce = asInt(row.get("ce"));
        int total = ca + ce;
        double instability = total == 0 ? 0.0 : Math.round(((double) ce / total) * 100.0) / 100.0;

        return new CouplingMetricsResponse(nodeId, normalizedKind, ca, ce, instability);
    }

    private int asInt(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }

    public record CouplingMetricsResponse(
            String nodeId,
            String nodeKind,
            int afferentCoupling,
            int efferentCoupling,
            double instability
    ) {
    }
}
