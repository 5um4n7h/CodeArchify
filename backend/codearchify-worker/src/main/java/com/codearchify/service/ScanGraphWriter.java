package com.codearchify.service;


import com.codearchify.config.Neo4jReadRetry;
import com.codearchify.dto.ParsedMethod;
import com.codearchify.dto.ParsedModule;
import com.codearchify.dto.ParsedType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.stereotype.Service;

import java.util.*;

@Service
public class ScanGraphWriter {
    private static final Logger log = LoggerFactory.getLogger(ScanGraphWriter.class);

    private final Neo4jClient neo4jClient;
    private final Neo4jReadRetry neo4jReadRetry;

    public ScanGraphWriter(Neo4jClient neo4jClient, Neo4jReadRetry neo4jReadRetry) {
        this.neo4jClient = neo4jClient;
        this.neo4jReadRetry = neo4jReadRetry;
    }

    public void createScan(String projectId, String scanId, String name) {
        neo4jClient.query("""
                            MATCH (p:Project {projectId: $projectId})
                            CREATE (p)-[:HAS_SCAN]->(s:Scan {
                            scanId: $scanId,
                            name: $name,
                            status: 'RUNNING',
                            startedAt: datetime(),
                            analysisVersion: 'mvp-1'
                        })
                        """)
                .bind(projectId).to("projectId")
                .bind(scanId).to("scanId")
                .bind(name).to("name")
                .run();
    }

    public void writeType(String projectId, String scanId, ParsedType type) {
        String packageName = type.packageName().isBlank()
                ? "(default)"
                : type.packageName();

        String packageId = projectId + ":" + scanId + ":package:" + packageName;
        String typeId = projectId + ":" + scanId + ":type:" + type.qualifiedName();

        String secondaryLabel = resolveTypeLabel(type.kind());
        String setLabelClause = secondaryLabel == null ? "" : "\n                        SET t:" + secondaryLabel;

        neo4jClient.query("""
                        MATCH (s:Scan {scanId: $scanId})
                        MERGE (s)-[:HAS_PACKAGE]->(p:Package {packageId: $packageId})
                        SET p.name = $packageName,
                            p.qualifiedName = $packageName
                        
                        MERGE (p)-[:CONTAINS]->(t:Type {typeId: $typeId})""" + setLabelClause + """
                        
                        SET t.name = $typeName,
                            t.qualifiedName = $qualifiedName,
                            t.kind = $kind,
                            t.filePath = $filePath,
                            t.startLine = $startLine,
                            t.endLine = $endLine,
                            t.extendedTypes = $extendedTypes,
                            t.implementedTypes = $implementedTypes,
                            t.imports = $imports,
                            t.injectedTypes = $injectedTypes
                        """)
                .bind(scanId).to("scanId")
                .bind(packageId).to("packageId")
                .bind(packageName).to("packageName")
                .bind(typeId).to("typeId")
                .bind(type.name()).to("typeName")
                .bind(type.qualifiedName()).to("qualifiedName")
                .bind(type.kind()).to("kind")
                .bind(type.filePath()).to("filePath")
                .bind(type.startLine()).to("startLine")
                .bind(type.endLine()).to("endLine")
                .bind(type.extendedTypes()).to("extendedTypes")
                .bind(type.implementedTypes()).to("implementedTypes")
                .bind(type.imports()).to("imports")
                .bind(type.injectedTypes()).to("injectedTypes")
                .run();

        for (ParsedMethod method : type.methods()) {
            writeMethod(typeId, method);
        }
    }

    private static final int BATCH_SIZE = 500;

    public void writeTypes(String scanId, List<ParsedType> types, List<ParsedModule> modules) {
        if (types == null || types.isEmpty()) {
            log.warn("No parsed types to persist for scanId={}", scanId);
            return;
        }
        long writeStartedAt = System.nanoTime();

        Map<String, Map<String, Object>> uniquePackages = new LinkedHashMap<>();
        Map<String, List<Map<String, Object>>> typesByLabel = new LinkedHashMap<>();
        List<Map<String, Object>> methodRows = new ArrayList<>();

        for (ParsedType type : types) {
            String packageName = (type.packageName() == null || type.packageName().isBlank())
                    ? "(default)"
                    : type.packageName();
            String packageId = scanId + ":" + packageName;
            String typeId = scanId + ":" + type.qualifiedName();

            uniquePackages.putIfAbsent(packageId, Map.of(
                    "packageId", packageId,
                    "packageName", packageName
            ));

            Map<String, Object> typeRow = new LinkedHashMap<>();
            typeRow.put("packageId", packageId);
            typeRow.put("typeId", typeId);
            typeRow.put("typeName", type.name());
            typeRow.put("qualifiedName", type.qualifiedName());
            typeRow.put("kind", type.kind());
            typeRow.put("filePath", type.filePath());
            typeRow.put("startLine", type.startLine());
            typeRow.put("endLine", type.endLine());
            typeRow.put("extendedTypes", type.extendedTypes());
            typeRow.put("implementedTypes", type.implementedTypes());
            typeRow.put("imports", type.imports());
            typeRow.put("injectedTypes", type.injectedTypes());

            String secondaryLabel = resolveTypeLabel(type.kind());
            String labelKey = secondaryLabel == null ? "" : secondaryLabel;
            typesByLabel.computeIfAbsent(labelKey, ignored -> new ArrayList<>()).add(typeRow);

            for (ParsedMethod method : type.methods()) {
                Map<String, Object> methodRow = new LinkedHashMap<>();
                methodRow.put("typeId", typeId);
                methodRow.put("methodId", typeId + ":method:" + method.signature());
                methodRow.put("name", method.name());
                methodRow.put("kind", method.kind());
                methodRow.put("signature", method.signature());
                methodRow.put("returnType", method.returnType());
                methodRow.put("startLine", method.startLine());
                methodRow.put("endLine", method.endLine());
                methodRow.put("parameterNames", method.parameters().stream().map(p -> p.name()).toList());
                methodRow.put("parameterTypes", method.parameters().stream().map(p -> p.type()).toList());
                methodRow.put("rawCalls", method.calls());
                methodRows.add(methodRow);
            }
        }

        int methodCount = methodRows.size();
        int packageBatchCount = (uniquePackages.size() + BATCH_SIZE - 1) / BATCH_SIZE;
        int typeBatchCount = typesByLabel.values().stream()
                .mapToInt(rows -> (rows.size() + BATCH_SIZE - 1) / BATCH_SIZE)
                .sum();
        int methodBatchCount = (methodCount + BATCH_SIZE - 1) / BATCH_SIZE;
        log.info("Prepared Neo4j graph writes: packages={}, types={}, methods={}, packageBatches={}, typeBatches={}, methodBatches={}",
                uniquePackages.size(), types.size(), methodCount, packageBatchCount, typeBatchCount, methodBatchCount);

        int packageBatchNumber = 0;
        for (List<Map<String, Object>> batch : partition(new ArrayList<>(uniquePackages.values()), BATCH_SIZE)) {
            log.debug("Writing package batch {}/{} (rows={})", ++packageBatchNumber, packageBatchCount, batch.size());
            neo4jClient.query("""
                            UNWIND $rows AS row
                            MATCH (s:Scan {scanId: $scanId})
                            MERGE (s)-[:HAS_PACKAGE]->(p:Package {packageId: row.packageId})
                            SET p.name = row.packageName,
                                p.qualifiedName = row.packageName
                            """)
                    .bind(scanId).to("scanId")
                    .bind(batch).to("rows")
                    .run();
        }

        List<Map<String, Object>> moduleRows = modules.stream().map(module -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("moduleId", module.moduleId());
            row.put("name", module.name());
            row.put("basePackage", module.basePackage());
            row.put("detection", module.detection());
            row.put("moduleType", module.moduleType());
            row.put("namedInterfaces", module.namedInterfaces());
            row.put("allowedDependencies", module.allowedDependencies());
            row.put("dependencies", module.dependencies());
            row.put("violations", module.violations());
            row.put("packageNames", module.packageNames());
            row.put("packageIds", module.packageNames().stream().map(name -> scanId + ":" + name).toList());
            row.put("dependencyIds", module.dependencyIds());
            return row;
        }).toList();
        if (!moduleRows.isEmpty()) {
            neo4jClient.query("""
                            UNWIND $rows AS row
                            MATCH (s:Scan {scanId: $scanId})
                            MERGE (s)-[:HAS_MODULE]->(m:Module {moduleId: row.moduleId})
                            SET m.name = row.name,
                                m.basePackage = row.basePackage,
                                m.detection = row.detection,
                                m.moduleType = row.moduleType,
                                m.namedInterfaces = row.namedInterfaces,
                                m.allowedDependencies = row.allowedDependencies,
                                m.dependencies = row.dependencies,
                                m.violations = row.violations,
                                m.packageNames = row.packageNames
                            """)
                    .bind(scanId).to("scanId")
                    .bind(moduleRows).to("rows")
                    .run();
            List<Map<String, Object>> modulePackageRows = modules.stream()
                    .flatMap(module -> module.packageNames().stream()
                            .map(packageName -> Map.<String, Object>of(
                                    "moduleId", module.moduleId(), "packageId", scanId + ":" + packageName)))
                    .toList();
            if (!modulePackageRows.isEmpty()) {
                neo4jClient.query("""
                                UNWIND $rows AS row
                                MATCH (m:Module {moduleId: row.moduleId})
                                MATCH (p:Package {packageId: row.packageId})
                                MERGE (m)-[:CONTAINS]->(p)
                                """)
                        .bind(modulePackageRows).to("rows")
                        .run();
            }
            List<Map<String, Object>> moduleDependencyRows = modules.stream()
                    .flatMap(module -> module.dependencyIds().stream()
                            .map(dependencyId -> Map.<String, Object>of(
                                    "moduleId", module.moduleId(), "dependencyId", dependencyId)))
                    .toList();
            if (!moduleDependencyRows.isEmpty()) {
                neo4jClient.query("""
                                UNWIND $rows AS row
                                MATCH (source:Module {moduleId: row.moduleId})
                                MATCH (target:Module {moduleId: row.dependencyId})
                                MERGE (source)-[:DEPENDS_ON_MODULE]->(target)
                                """)
                        .bind(moduleDependencyRows).to("rows")
                        .run();
            }
        }

        int typeBatchNumber = 0;
        for (Map.Entry<String, List<Map<String, Object>>> entry : typesByLabel.entrySet()) {
            String setLabelClause = entry.getKey().isEmpty() ? "" : "\n                            SET t:" + entry.getKey();
            for (List<Map<String, Object>> batch : partition(entry.getValue(), BATCH_SIZE)) {
                log.debug("Writing type batch {}/{} (label={}, rows={})",
                        ++typeBatchNumber, typeBatchCount, entry.getKey().isEmpty() ? "Type" : entry.getKey(), batch.size());
                neo4jClient.query("""
                                UNWIND $rows AS row
                                MATCH (p:Package {packageId: row.packageId})
                                MERGE (p)-[:CONTAINS]->(t:Type {typeId: row.typeId})""" + setLabelClause + """
                                
                                SET t.name = row.typeName,
                                    t.qualifiedName = row.qualifiedName,
                                    t.kind = row.kind,
                                    t.filePath = row.filePath,
                                    t.startLine = row.startLine,
                                    t.endLine = row.endLine,
                                    t.extendedTypes = row.extendedTypes,
                                    t.implementedTypes = row.implementedTypes,
                                    t.imports = row.imports,
                                    t.injectedTypes = row.injectedTypes
                                """)
                        .bind(batch).to("rows")
                        .run();
            }
        }

        int methodBatchNumber = 0;
        for (List<Map<String, Object>> batch : partition(methodRows, BATCH_SIZE)) {
            log.debug("Writing method batch {}/{} (rows={})", ++methodBatchNumber, methodBatchCount, batch.size());
            neo4jClient.query("""
                            UNWIND $rows AS row
                            MATCH (t:Type {typeId: row.typeId})
                            MERGE (t)-[:DECLARES]->(m:Method {methodId: row.methodId})
                            SET m.name = row.name,
                                m.kind = row.kind,
                                m.signature = row.signature,
                                m.returnType = row.returnType,
                                m.startLine = row.startLine,
                                m.endLine = row.endLine,
                                m.parameterNames = row.parameterNames,
                                m.parameterTypes = row.parameterTypes,
                                m.rawCalls = row.rawCalls
                            """)
                    .bind(batch).to("rows")
                    .run();
        }
        log.info("Finished base graph writes: scanId={}, elapsedMs={}",
                scanId, (System.nanoTime() - writeStartedAt) / 1_000_000);
    }

    private <T> List<List<T>> partition(List<T> items, int size) {
        List<List<T>> batches = new ArrayList<>();
        for (int i = 0; i < items.size(); i += size) {
            batches.add(items.subList(i, Math.min(i + size, items.size())));
        }
        return batches;
    }

    private String resolveTypeLabel(String kind) {
        if (kind == null) {
            return null;
        }
        return switch (kind.toUpperCase()) {
            case "CLASS" -> "Class";
            case "INTERFACE" -> "Interface";
            case "ENUM" -> "Enum";
            case "RECORD" -> "Record";
            default -> null;
        };
    }

    private void writeMethod(String typeId, ParsedMethod method) {
        String methodId = typeId + ":method:" + method.signature();

        neo4jClient.query("""
                                        MATCH (t:Type {typeId: $typeId})
                                        MERGE (t)-[:DECLARES]->(m:Method {methodId: $methodId})
                                        SET m.name = $name,
                                            m.kind = $kind,
                                            m.signature = $signature,
                                            m.returnType = $returnType,
                                            m.startLine = $startLine,
                                            m.endLine = $endLine,
                                            m.parameterNames = $parameterNames,
                                            m.parameterTypes = $parameterTypes,
                                            m.rawCalls = $rawCalls
                        """)
                .bind(typeId).to("typeId")
                .bind(methodId).to("methodId")
                .bind(method.name()).to("name")
                .bind(method.kind()).to("kind")
                .bind(method.signature()).to("signature")
                .bind(method.returnType()).to("returnType")
                .bind(method.startLine()).to("startLine")
                .bind(method.endLine()).to("endLine")
                .bind(method.parameters().stream().map(p -> p.name()).toList())
                .to("parameterNames")
                .bind(method.parameters().stream().map(p -> p.type()).toList())
                .to("parameterTypes")
                .bind(method.calls())
                .to("rawCalls")
                .run();
    }

    public void completeScan(String scanId, int parsedFileCount) {
        long completionStartedAt = System.nanoTime();
        log.info("Starting graph finalization: scanId={}, parsedFiles={}", scanId, parsedFileCount);
        createPackageDependencyEdges(scanId);
        createMethodCallEdges(scanId);
        clearRawCalls(scanId);
        neo4jClient.query("""
                        MATCH (s:Scan {scanId: $scanId})
                        SET s.status = 'COMPLETED',
                            s.completedAt = datetime(),
                            s.parsedFileCount = $parsedFileCount
                        """)
                .bind(scanId).to("scanId")
                .bind(parsedFileCount).to("parsedFileCount")
                .run();
        log.info("Graph finalization and COMPLETED status persisted: scanId={}, elapsedMs={}",
                scanId, (System.nanoTime() - completionStartedAt) / 1_000_000);
    }

    private void clearRawCalls(String scanId) {
        neo4jClient.query("""
                        MATCH (:Scan {scanId: $scanId})-[:HAS_PACKAGE]->(:Package)
                              -[:CONTAINS]->(:Type)-[:DECLARES]->(m:Method)
                        WHERE m.rawCalls IS NOT NULL
                        REMOVE m.rawCalls
                        """)
                .bind(scanId).to("scanId")
                .run();
    }

    private void createPackageDependencyEdges(String scanId) {
        long startedAt = System.nanoTime();
        Collection<Map<String, Object>> packageRows = neo4jReadRetry.execute(() -> neo4jClient.query("""
                        MATCH (:Scan {scanId: $scanId})-[:HAS_PACKAGE]->(pkg:Package)
                        RETURN pkg.packageId AS packageId,
                               pkg.name AS packageName
                        """)
                .bind(scanId).to("scanId")
                .fetch()
                .all());

        Map<String, String> packageIdByName = new java.util.HashMap<>();
        for (Map<String, Object> row : packageRows) {
            packageIdByName.put(
                    String.valueOf(row.get("packageName")),
                    String.valueOf(row.get("packageId"))
            );
        }

        Collection<Map<String, Object>> typeRows = neo4jReadRetry.execute(() -> neo4jClient.query("""
                        MATCH (:Scan {scanId: $scanId})-[:HAS_PACKAGE]->
                              (source:Package)-[:CONTAINS]->(type:Type)
                        RETURN source.packageId AS sourcePackageId,
                               type.imports AS imports,
                               type.qualifiedName AS qualifiedName
                        """)
                .bind(scanId).to("scanId")
                .fetch()
                .all());

        // Only imports resolving to types in this scan are included.
        Map<String, String> typePackageByQualifiedName = new java.util.HashMap<>();

        Collection<Map<String, Object>> typePackageRows = neo4jReadRetry.execute(() -> neo4jClient.query("""
                        MATCH (:Scan {scanId: $scanId})-[:HAS_PACKAGE]->
                              (pkg:Package)-[:CONTAINS]->(type:Type)
                        RETURN type.qualifiedName AS qualifiedName,
                               pkg.packageId AS packageId
                        """)
                .bind(scanId).to("scanId")
                .fetch()
                .all());

        for (Map<String, Object> row : typePackageRows) {
            typePackageByQualifiedName.put(
                    String.valueOf(row.get("qualifiedName")),
                    String.valueOf(row.get("packageId"))
            );
        }

        Map<String, Integer> importCounts = new java.util.HashMap<>();

        for (Map<String, Object> row : typeRows) {
            String sourceId = String.valueOf(row.get("sourcePackageId"));
            Object importsValue = row.get("imports");

            if (!(importsValue instanceof Collection<?> imports)) {
                continue;
            }

            for (Object value : imports) {
                if (value == null) {
                    continue;
                }

                String importedName = value.toString();
                String targetId;

                if (importedName.endsWith(".*")) {
                    // A wildcard import names a package directly.
                    String importedPackage =
                            importedName.substring(0, importedName.length() - 2);
                    targetId = packageIdByName.get(importedPackage);
                } else {
                    // An explicit import is included only if its type exists
                    // in this scan.
                    targetId = typePackageByQualifiedName.get(importedName);
                }

                if (targetId == null || targetId.equals(sourceId)) {
                    continue;
                }

                String key = sourceId + "\u0000" + targetId;
                importCounts.merge(key, 1, Integer::sum);
            }
        }

        if (importCounts.isEmpty()) {
            log.info("No internal package dependency edges found: scanId={}, packages={}, types={}, elapsedMs={}",
                    scanId, packageRows.size(), typeRows.size(), (System.nanoTime() - startedAt) / 1_000_000);
            return;
        }

        List<Map<String, Object>> dependencies = new java.util.ArrayList<>();

        for (Map.Entry<String, Integer> entry : importCounts.entrySet()) {
            String[] ids = entry.getKey().split("\u0000", 2);

            dependencies.add(Map.of(
                    "sourceId", ids[0],
                    "targetId", ids[1],
                    "importCount", entry.getValue()
            ));
        }

        neo4jClient.query("""
                        UNWIND $dependencies AS dependency
                        MATCH (source:Package {packageId: dependency.sourceId})
                        MATCH (target:Package {packageId: dependency.targetId})
                        MERGE (source)-[relation:DEPENDS_ON]->(target)
                        SET relation.importCount = dependency.importCount
                        """)
                .bind(dependencies).to("dependencies")
                .run();
        log.info("Persisted package dependency edges: scanId={}, packages={}, types={}, edges={}, elapsedMs={}",
                scanId, packageRows.size(), typeRows.size(), dependencies.size(),
                (System.nanoTime() - startedAt) / 1_000_000);
    }

    private record MethodInfo(String methodId, List<String> erasedSimpleParamTypes, boolean varArgs) {
    }

    private void createMethodCallEdges(String scanId) {
        long startedAt = System.nanoTime();
        Collection<Map<String, Object>> methodRows = neo4jReadRetry.execute(() -> neo4jClient.query("""
                        MATCH (:Scan {scanId: $scanId})-[:HAS_PACKAGE]->(:Package)
                              -[:CONTAINS]->(t:Type)-[:DECLARES]->(m:Method)
                        RETURN m.methodId AS methodId,
                               t.qualifiedName AS typeQualifiedName,
                               m.name AS methodName,
                               coalesce(m.parameterTypes, []) AS parameterTypes,
                               coalesce(m.signature, '') AS signature,
                               coalesce(m.rawCalls, []) AS rawCalls
                        """)
                .bind(scanId).to("scanId")
                .fetch()
                .all());

        if (methodRows.isEmpty()) {
            log.info("No methods available for call-edge generation: scanId={}", scanId);
            return;
        }

        Map<String, List<MethodInfo>> methodsByTypeAndName = new HashMap<>();
        for (Map<String, Object> row : methodRows) {
            String methodId = String.valueOf(row.get("methodId"));
            String typeQname = String.valueOf(row.get("typeQualifiedName"));
            String methodName = String.valueOf(row.get("methodName"));
            String signature = String.valueOf(row.get("signature"));

            List<String> paramTypes = new ArrayList<>();
            Object paramTypesValue = row.get("parameterTypes");
            if (paramTypesValue instanceof Collection<?> col) {
                for (Object item : col) {
                    paramTypes.add(erasedSimpleParamType(item == null ? "" : item.toString()));
                }
            }
            boolean isVarArgs = signature.contains("...");
            String key = typeQname + "#" + methodName;
            methodsByTypeAndName.computeIfAbsent(key, ignored -> new ArrayList<>())
                    .add(new MethodInfo(methodId, paramTypes, isVarArgs));
        }

        Set<String> edgeKeys = new LinkedHashSet<>();
        List<Map<String, Object>> edges = new ArrayList<>();

        for (Map<String, Object> row : methodRows) {
            Object rawCallsValue = row.get("rawCalls");
            if (!(rawCallsValue instanceof Collection<?> rawCalls) || rawCalls.isEmpty()) {
                continue;
            }
            String callerId = String.valueOf(row.get("methodId"));

            for (Object rawCallObj : rawCalls) {
                if (rawCallObj == null) {
                    continue;
                }
                String rawCall = rawCallObj.toString();
                String[] parts = rawCall.split("#", -1);
                if (parts.length < 2) {
                    continue;
                }

                String key = parts[0] + "#" + parts[1];
                List<MethodInfo> candidates = methodsByTypeAndName.get(key);
                if (candidates == null || candidates.isEmpty()) {
                    continue;
                }

                Integer arity = null;
                if (parts.length >= 3 && !parts[2].isBlank()) {
                    try {
                        arity = Integer.parseInt(parts[2]);
                    } catch (NumberFormatException ignored) {
                        arity = null;
                    }
                }

                List<String> targetParams = null;
                if (parts.length >= 4) {
                    if (parts[3].isBlank()) {
                        targetParams = List.of();
                    } else {
                        targetParams = Arrays.stream(parts[3].split(",", -1))
                                .map(this::erasedSimpleParamType)
                                .toList();
                    }
                }

                List<MethodInfo> matched = matchOverloads(candidates, arity, targetParams);
                for (MethodInfo callee : matched) {
                    if (callerId.equals(callee.methodId())) {
                        continue;
                    }
                    String edgeKey = callerId + "\u0000" + callee.methodId();
                    if (edgeKeys.add(edgeKey)) {
                        edges.add(Map.of("callerId", callerId, "calleeId", callee.methodId()));
                    }
                }
            }
        }

        if (edges.isEmpty()) {
            log.info("No internal method call edges found: scanId={}, methods={}, elapsedMs={}",
                    scanId, methodRows.size(), (System.nanoTime() - startedAt) / 1_000_000);
            return;
        }

        List<List<Map<String, Object>>> edgeBatches = partition(edges, BATCH_SIZE);
        int edgeBatchNumber = 0;
        for (List<Map<String, Object>> batch : edgeBatches) {
            log.debug("Writing method-call edge batch {}/{} (rows={})",
                    ++edgeBatchNumber, edgeBatches.size(), batch.size());
            neo4jClient.query("""
                            UNWIND $edges AS edge
                            MATCH (caller:Method {methodId: edge.callerId})
                            MATCH (callee:Method {methodId: edge.calleeId})
                            MERGE (caller)-[:CALLS]->(callee)
                            """)
                    .bind(batch).to("edges")
                    .run();
        }
        log.info("Persisted method-call edges: scanId={}, methods={}, edges={}, elapsedMs={}",
                scanId, methodRows.size(), edges.size(), (System.nanoTime() - startedAt) / 1_000_000);
    }

    private List<MethodInfo> matchOverloads(
            List<MethodInfo> candidates,
            Integer arity,
            List<String> targetParams
    ) {
        if (candidates.size() == 1 && targetParams == null && arity == null) {
            return candidates;
        }

        // Exact parameter type match when symbol solver supplied parameter types.
        if (targetParams != null) {
            List<MethodInfo> exact = new ArrayList<>();
            for (MethodInfo candidate : candidates) {
                if (candidate.erasedSimpleParamTypes().equals(targetParams)) {
                    exact.add(candidate);
                }
            }
            if (!exact.isEmpty()) {
                return exact;
            }
        }

        // Arity match (exact or varargs-compatible).
        if (arity != null) {
            List<MethodInfo> exactArity = new ArrayList<>();
            List<MethodInfo> varArgsMatch = new ArrayList<>();
            for (MethodInfo candidate : candidates) {
                int paramCount = candidate.erasedSimpleParamTypes().size();
                if (paramCount == arity) {
                    exactArity.add(candidate);
                } else if (candidate.varArgs() && arity >= Math.max(0, paramCount - 1)) {
                    varArgsMatch.add(candidate);
                }
            }
            if (!exactArity.isEmpty()) {
                return exactArity;
            }
            if (!varArgsMatch.isEmpty()) {
                return varArgsMatch;
            }
            // Fall back to name match only when unambiguous.
            return candidates.size() == 1 ? candidates : List.of();
        }

        // No arity (e.g. method reference): link all matching names.
        return candidates;
    }

    private String erasedSimpleParamType(String type) {
        String s = type == null ? "" : type.trim();
        int angle = s.indexOf('<');
        if (angle >= 0) {
            s = s.substring(0, angle).trim();
        }
        if (s.endsWith("...")) {
            s = s.substring(0, s.length() - 3).trim();
        }
        String arraySuffix = "";
        while (s.endsWith("[]")) {
            arraySuffix += "[]";
            s = s.substring(0, s.length() - 2).trim();
        }
        int lastDot = s.lastIndexOf('.');
        String simple = lastDot >= 0 ? s.substring(lastDot + 1) : s;
        return simple + arraySuffix;
    }

    public void failScan(String scanId, String errorMessage) {
        log.warn("Persisting FAILED scan status: scanId={}, reason={}", scanId, errorMessage);
        neo4jClient.query("""
                        MATCH (s:Scan {scanId: $scanId})
                        SET s.status = 'FAILED',
                            s.completedAt = datetime(),
                            s.errorMessage = $errorMessage
                        """)
                .bind(scanId).to("scanId")
                .bind(errorMessage).to("errorMessage")
                .run();
    }
}