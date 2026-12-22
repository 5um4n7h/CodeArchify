package com.codearchify.service;

import com.codearchify.config.Neo4jReadRetry;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Detects package-level circular dependencies from persisted DEPENDS_ON edges.
 */
@Service
public class CircularDependencyService {
    private final Neo4jClient neo4jClient;
    private final Neo4jReadRetry neo4jReadRetry;

    public CircularDependencyService(Neo4jClient neo4jClient, Neo4jReadRetry neo4jReadRetry) {
        this.neo4jClient = neo4jClient;
        this.neo4jReadRetry = neo4jReadRetry;
    }

    public CircularDependencyResponse getCircularDependencies(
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
                              -[:HAS_PACKAGE]->(start:Package)
                        MATCH path = (start)-[:DEPENDS_ON*2..10]->(start)
                        RETURN [n IN nodes(path) | n.name] AS packages,
                               [r IN relationships(path) | coalesce(r.importCount, 1)] AS importCounts
                        """)
                .bind(projectId).to("projectId")
                .bind(scanId).to("scanId")
                .fetch()
                .all());

        Map<String, CircularDependency> uniqueCycles = new LinkedHashMap<>();

        for (Map<String, Object> row : rows) {
            List<String> packages = toStringList(row.get("packages"));
            List<Integer> importCounts = toIntList(row.get("importCounts"));

            if (packages.size() < 3 || importCounts.size() != packages.size() - 1) {
                continue;
            }

            // Normalize rotated cycles (e.g. A->B->A vs B->A->B) by starting at the
            // lexicographically smallest package in the cycle.
            int cycleLen = packages.size() - 1;
            int minIndex = 0;
            for (int i = 1; i < cycleLen; i++) {
                if (packages.get(i).compareTo(packages.get(minIndex)) < 0) {
                    minIndex = i;
                }
            }

            List<String> normalizedPackages = new ArrayList<>(cycleLen + 1);
            List<CycleHop> hops = new ArrayList<>(cycleLen);

            for (int i = 0; i < cycleLen; i++) {
                int idx = (minIndex + i) % cycleLen;
                int nextIdx = (minIndex + i + 1) % cycleLen;
                String from = packages.get(idx);
                String to = packages.get(nextIdx);
                int count = importCounts.get(idx);

                normalizedPackages.add(from);
                hops.add(new CycleHop(from, to, count));
            }
            normalizedPackages.add(normalizedPackages.get(0));

            String key = String.join("->", normalizedPackages);
            uniqueCycles.computeIfAbsent(key, ignored -> {
                boolean runtimeRisk = hasRuntimeRisk(scanId, hops);
                String severityLabel = runtimeRisk ? "Runtime error" : "No runtime error";
                return new CircularDependency(
                        List.copyOf(normalizedPackages),
                        List.copyOf(hops),
                        buildExplanation(hops),
                        runtimeRisk,
                        severityLabel
                );
            });
        }

        List<CircularDependency> cycles = List.copyOf(uniqueCycles.values());
        return new CircularDependencyResponse(cycles.size(), cycles);
    }

    private String buildExplanation(List<CycleHop> hops) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < hops.size(); i++) {
            CycleHop hop = hops.get(i);
            if (i > 0) {
                sb.append(i == hops.size() - 1 ? ", and " : ", ");
            }
            sb.append(hop.from())
                    .append(" imports ")
                    .append(hop.importCount())
                    .append(hop.importCount() == 1 ? " type from " : " types from ")
                    .append(hop.to());
        }
        sb.append(", forming a ")
                .append(hops.size())
                .append("-package circular dependency.");
        return sb.toString();
    }

    private List<String> toStringList(Object value) {
        if (!(value instanceof Collection<?> list)) {
            return List.of();
        }
        List<String> result = new ArrayList<>(list.size());
        for (Object item : list) {
            result.add(item == null ? "" : item.toString());
        }
        return result;
    }

    private List<Integer> toIntList(Object value) {
        if (!(value instanceof Collection<?> list)) {
            return List.of();
        }
        List<Integer> result = new ArrayList<>(list.size());
        for (Object item : list) {
            result.add(item instanceof Number n ? n.intValue() : 1);
        }
        return result;
    }

    /**
     * A cycle poses a runtime bean-creation risk only if every hop in the cycle
     * imports at least one concrete CLASS (as opposed to only RECORD/INTERFACE/ENUM types).
     */
    private boolean hasRuntimeRisk(String scanId, List<CycleHop> hops) {
        for (CycleHop hop : hops) {
            Collection<Map<String, Object>> classHops = neo4jReadRetry.execute(() -> neo4jClient.query("""
                            MATCH (:Scan {scanId: $scanId})-[:HAS_PACKAGE]->(fromPkg:Package {name: $fromPkg})
                                  -[:CONTAINS]->(fromType:Type)
                            MATCH (:Scan {scanId: $scanId})-[:HAS_PACKAGE]->(toPkg:Package {name: $toPkg})
                                  -[:CONTAINS]->(toType:Type)
                            WHERE toType.kind = 'CLASS'
                              AND toType.qualifiedName IN coalesce(fromType.injectedTypes, [])
                            RETURN count(toType) AS classCount
                            """)
                    .bind(scanId).to("scanId")
                    .bind(hop.from()).to("fromPkg")
                    .bind(hop.to()).to("toPkg")
                    .fetch()
                    .all());

            long count = classHops.isEmpty()
                    ? 0
                    : ((Number) classHops.iterator().next().get("classCount")).longValue();
            if (count == 0) {
                return false;
            }
        }
        return true;
    }

    public record CycleHop(String from, String to, int importCount) {
    }

    public record CircularDependency(
            List<String> packages,
            List<CycleHop> hops,
            String explanation,
            boolean runtimeRisk,
            String severityLabel
    ) {
    }

    public record CircularDependencyResponse(
            int cycleCount,
            List<CircularDependency> cycles
    ) {
    }
}
