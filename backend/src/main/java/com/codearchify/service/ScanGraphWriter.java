package com.codearchify.service;


import com.codearchify.dto.ParsedMethod;
import com.codearchify.dto.ParsedType;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.stereotype.Service;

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

        neo4jClient.query("""
                        MATCH (s:Scan {scanId: $scanId})
                        MERGE (s)-[:HAS_PACKAGE]->(p:Package {packageId: $packageId})
                        SET p.name = $packageName,
                            p.qualifiedName = $packageName
                        
                        MERGE (p)-[:CONTAINS]->(t:Type {typeId: $typeId})
                        SET t.name = $typeName,
                            t.qualifiedName = $qualifiedName,
                            t.kind = $kind,
                            t.filePath = $filePath,
                            t.startLine = $startLine,
                            t.endLine = $endLine,
                            t.extendedTypes = $extendedTypes,
                            t.implementedTypes = $implementedTypes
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
                .run();

        for (ParsedMethod method : type.methods()) {
            writeMethod(typeId, method);
        }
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
                                            m.parameterTypes = $parameterTypes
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
                .run();
    }

    public void completeScan(String scanId, int parsedFileCount) {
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