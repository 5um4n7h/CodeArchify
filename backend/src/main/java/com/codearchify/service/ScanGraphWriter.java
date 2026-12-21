package com.codearchify.service;


import com.codearchify.dto.ParsedMethod;
import com.codearchify.dto.ParsedType;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.List;
import java.util.Map;

@Service
public class ScanGraphWriter {
    private final Neo4jClient neo4jClient;

    public ScanGraphWriter(Neo4jClient neo4jClient) {
        this.neo4jClient = neo4jClient;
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

        createPackageDependencyEdges(scanId);
        createMethodCallEdges(scanId);
        neo4jClient.query("""
                        MATCH (s:Scan {scanId: $scanId})
                        SET s.status = 'COMPLETED',
                            s.completedAt = datetime(),
                            s.parsedFileCount = $parsedFileCount
                        """)
                .bind(scanId).to("scanId")
                .bind(parsedFileCount).to("parsedFileCount")
                .run();
    }

    private void createPackageDependencyEdges(String scanId) {
        Collection<Map<String, Object>> packageRows = neo4jClient.query("""
                        MATCH (:Scan {scanId: $scanId})-[:HAS_PACKAGE]->(pkg:Package)
                        RETURN pkg.packageId AS packageId,
                               pkg.name AS packageName
                        """)
                .bind(scanId).to("scanId")
                .fetch()
                .all();

        Map<String, String> packageIdByName = new java.util.HashMap<>();
        for (Map<String, Object> row : packageRows) {
            packageIdByName.put(
                    String.valueOf(row.get("packageName")),
                    String.valueOf(row.get("packageId"))
            );
        }

        Collection<Map<String, Object>> typeRows = neo4jClient.query("""
                        MATCH (:Scan {scanId: $scanId})-[:HAS_PACKAGE]->
                              (source:Package)-[:CONTAINS]->(type:Type)
                        RETURN source.packageId AS sourcePackageId,
                               type.imports AS imports,
                               type.qualifiedName AS qualifiedName
                        """)
                .bind(scanId).to("scanId")
                .fetch()
                .all();

        // Only imports resolving to types in this scan are included.
        Map<String, String> typePackageByQualifiedName = new java.util.HashMap<>();

        Collection<Map<String, Object>> typePackageRows = neo4jClient.query("""
                        MATCH (:Scan {scanId: $scanId})-[:HAS_PACKAGE]->
                              (pkg:Package)-[:CONTAINS]->(type:Type)
                        RETURN type.qualifiedName AS qualifiedName,
                               pkg.packageId AS packageId
                        """)
                .bind(scanId).to("scanId")
                .fetch()
                .all();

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
    }

    private void createMethodCallEdges(String scanId) {
        neo4jClient.query("""
                        MATCH (:Scan {scanId: $scanId})-[:HAS_PACKAGE]->(:Package)
                              -[:CONTAINS]->(:Type)-[:DECLARES]->(caller:Method)
                        UNWIND coalesce(caller.rawCalls, []) AS rawCall
                        WITH caller,
                             split(rawCall, '#')[0] AS targetTypeQname,
                             split(rawCall, '#')[1] AS targetMethodName
                        MATCH (:Scan {scanId: $scanId})-[:HAS_PACKAGE]->(:Package)
                              -[:CONTAINS]->(targetType:Type {qualifiedName: targetTypeQname})
                              -[:DECLARES]->(callee:Method {name: targetMethodName})
                        WHERE caller.methodId <> callee.methodId
                        MERGE (caller)-[:CALLS]->(callee)
                        """)
                .bind(scanId).to("scanId")
                .run();
    }

    public void failScan(String scanId, String errorMessage) {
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