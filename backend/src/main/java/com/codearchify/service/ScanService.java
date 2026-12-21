package com.codearchify.service;

import com.codearchify.controller.ScanController;
import com.codearchify.repository.ProjectRepository;
import com.github.javaparser.JavaParser;
import com.github.javaparser.Problem;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.body.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.github.javaparser.ParserConfiguration;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipInputStream;

@Service
public class ScanService {
    private static final int MAX_ENTRIES = 5_000;
    private static final long MAX_TOTAL_BYTES = 50L * 1024 * 1024;
    private static final long MAX_ENTRY_BYTES = 5L * 1024 * 1024;

    private final ProjectRepository projectRepository;
    private final Neo4jClient neo4jClient;

    private static final Logger log = LoggerFactory.getLogger(ScanService.class);


    private final ScanGraphWriter graphWriter;
    private final JavaSourceExtractor sourceExtractor;

    public ScanService(
            ProjectRepository projectRepository, Neo4jClient neo4jClient,
            JavaSourceExtractor sourceExtractor,
            ScanGraphWriter graphWriter
    ) {
        this.projectRepository = projectRepository;
        this.neo4jClient = neo4jClient;
        this.sourceExtractor = sourceExtractor;
        this.graphWriter = graphWriter;
    }

    private final JavaParser javaParser = new JavaParser(
            new ParserConfiguration()
                    .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
    );


    public ScanSubmission submit(String projectId, MultipartFile archive) {
        if (!projectRepository.existsById(projectId)) {
            throw new IllegalArgumentException("Project not found: " + projectId);
        }

        String scanId = UUID.randomUUID().toString();
        String scanName = "Scan " + UUID.randomUUID()
                .toString()
                .substring(0, 8);

        graphWriter.createScan(projectId, scanId, scanName);

        int entries = 0;
        int parsedJavaFiles = 0;
        long totalBytes = 0;
        byte[] buffer = new byte[8192];

        try (var zip = new ZipInputStream(archive.getInputStream())) {
            var entry = zip.getNextEntry();

            while (entry != null) {
                if (++entries > MAX_ENTRIES) {
                    throw new IllegalArgumentException("ZIP contains too many entries");
                }

                boolean isJava = !entry.isDirectory()
                        && entry.getName().toLowerCase(Locale.ROOT).endsWith(".java");

                var source = isJava ? new ByteArrayOutputStream() : null;
                long entryBytes = 0;
                int read;

                while ((read = zip.read(buffer)) != -1) {
                    entryBytes += read;
                    totalBytes += read;

                    if (entryBytes > MAX_ENTRY_BYTES || totalBytes > MAX_TOTAL_BYTES) {
                        throw new IllegalArgumentException("ZIP expanded size exceeds the limit");
                    }

                    if (source != null) {
                        source.write(buffer, 0, read);
                    }
                }

                if (source != null) {
                    var result = javaParser.parse(
                            source.toString(java.nio.charset.StandardCharsets.UTF_8)
                    );

                    if (!result.isSuccessful()) {
                        var details = result.getProblems().stream()
                                .map(Problem::getVerboseMessage)
                                .collect(java.util.stream.Collectors.joining(System.lineSeparator()));

                        throw new IllegalArgumentException(
                                "Could not parse Java file " + entry.getName() + ":" +
                                        System.lineSeparator() + details
                        );
                    }
                    var compilationUnit = result.getResult().orElseThrow();
                    logCompilationUnit(entry.getName(), compilationUnit);
                    parsedJavaFiles++;

                    for (var type : sourceExtractor.extract(compilationUnit, entry.getName())) {
                        graphWriter.writeType(projectId, scanId, type);
                    }
                }


                zip.closeEntry();
                entry = zip.getNextEntry();
            }


        } catch (IllegalArgumentException e) {
            graphWriter.failScan(scanId, e.getMessage());
            throw e;
        } catch (IOException e) {
            graphWriter.failScan(scanId, e.getMessage());
            throw new IllegalArgumentException("Could not read uploaded ZIP", e);
        }

        if (parsedJavaFiles == 0) {
            IllegalArgumentException error =
                    new IllegalArgumentException("ZIP contains no parseable Java files");

            graphWriter.failScan(scanId, error.getMessage());
            throw error;
        }

        graphWriter.completeScan(scanId, parsedJavaFiles);
        return new ScanSubmission(scanId, "COMPLETED", parsedJavaFiles);

    }

    public record ScanSubmission(
            String scanId,
            String status,
            int parsedJavaFiles
    ) {
    }


    private void logCompilationUnit(String fileName, CompilationUnit unit) {
        String packageName = unit.getPackageDeclaration()
                .map(declaration -> declaration.getNameAsString())
                .orElse("(default package)");

        log.info("Parsed file: {}", fileName);
        log.info("  Package: {}", packageName);

        unit.getImports().forEach(importDecl ->
                log.info("  Import: {}", importDecl.getNameAsString()));

        unit.getTypes().forEach(this::logType);
    }

    private void logType(TypeDeclaration<?> type) {
        String kind = "type";

        if (type instanceof ClassOrInterfaceDeclaration declaration) {
            kind = declaration.isInterface() ? "interface" : "class";
            log.info("  Extends: {}", declaration.getExtendedTypes());
            log.info("  Implements: {}", declaration.getImplementedTypes());
        } else if (type instanceof EnumDeclaration) {
            kind = "enum";
        } else if (type instanceof RecordDeclaration) {
            kind = "record";
        } else if (type instanceof AnnotationDeclaration) {
            kind = "annotation";
        }

        log.info("  {}: {} (line {})",
                kind, type.getNameAsString(), lineOf(type));

        for (BodyDeclaration<?> member : type.getMembers()) {
            if (member instanceof MethodDeclaration method) {
                log.info("    Method: {}({}) -> {} (line {})",
                        method.getNameAsString(),
                        parameterTypes(method.getParameters()),
                        method.getTypeAsString(),
                        lineOf(method));
            } else if (member instanceof ConstructorDeclaration constructor) {
                log.info("    Constructor: {}({}) (line {})",
                        constructor.getNameAsString(),
                        parameterTypes(constructor.getParameters()),
                        lineOf(constructor));
            } else if (member instanceof TypeDeclaration<?> nestedType) {
                logType(nestedType);
            }
        }
    }

    private String parameterTypes(NodeList<Parameter> parameters) {
        return parameters.stream()
                .map(parameter -> parameter.getTypeAsString())
                .collect(java.util.stream.Collectors.joining(", "));
    }

    private int lineOf(Node node) {
        return node.getBegin()
                .map(position -> position.line)
                .orElse(-1);
    }

    public ScanQueryService.ScanResponse renameScan(
            String projectId,
            String scanId,
            String name
    ) {
        if (name == null || name.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Name cannot be blank"
            );
        }

        String normalizedName = name.trim();

        if (normalizedName.length() > 100) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Name cannot exceed 100 characters"
            );
        }

        Collection<Map<String, Object>> rows = neo4jClient.query("""
                                                MATCH (:Project {projectId: $projectId})
                              -[:HAS_SCAN]->(scan:Scan {scanId: $scanId})
                        SET scan.name = $name
                        RETURN scan.scanId AS scanId,
                               scan.name AS name,
                               scan.status AS status,
                               scan.startedAt AS startedAt,
                               scan.completedAt AS completedAt,
                               scan.parsedFileCount AS parsedFileCount,
                               scan.errorMessage AS errorMessage
                        """)
                .bind(projectId).to("projectId")
                .bind(scanId).to("scanId")
                .bind(normalizedName).to("name")
                .fetch()
                .all();

        if (rows.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Scan not found"
            );
        }

        Map<String, Object> row = rows.iterator().next();

        Object count = row.get("parsedFileCount");

        return new ScanQueryService.ScanResponse(
                row.get("scanId").toString(),
                row.get("name").toString(),
                row.get("status").toString(),
                row.get("startedAt") == null ? null : row.get("startedAt").toString(),
                row.get("completedAt") == null ? null : row.get("completedAt").toString(),
                count instanceof Number number ? number.intValue() : null,
                row.get("errorMessage") == null
                        ? null
                        : row.get("errorMessage").toString()
        );
    }

    public void deleteScan(String projectId, String scanId) {
        Collection<Map<String, Object>> rows = neo4jClient.query("""
                        MATCH (project:Project {projectId: $projectId})
                              -[:HAS_SCAN]->(scan:Scan {scanId: $scanId})
                        RETURN scan.scanId AS scanId
                        """)
                .bind(projectId).to("projectId")
                .bind(scanId).to("scanId")
                .fetch()
                .all();

        if (rows.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Scan not found"
            );
        }

        neo4jClient.query("""
                        MATCH (project:Project {projectId: $projectId})
                              -[:HAS_SCAN]->(scan:Scan {scanId: $scanId})
                        OPTIONAL MATCH (scan)-[:HAS_PACKAGE]->(pkg:Package)
                        OPTIONAL MATCH (pkg)-[:CONTAINS]->(type:Type)
                        OPTIONAL MATCH (type)-[:DECLARES]->(method:Method)
                        OPTIONAL MATCH (method)-[:INPUT|OUTPUT]->(detail)
                        WITH collect(DISTINCT scan) +
                             collect(DISTINCT pkg) +
                             collect(DISTINCT type) +
                             collect(DISTINCT method) +
                             collect(DISTINCT detail) AS nodes
                        UNWIND nodes AS node
                        WITH DISTINCT node
                        WHERE node IS NOT NULL
                        DETACH DELETE node
                        """)
                .bind(projectId).to("projectId")
                .bind(scanId).to("scanId")
                .run();
    }


}