package com.codearchify.service;

import com.codearchify.repository.ProjectRepository;
import com.github.javaparser.JavaParser;
import com.github.javaparser.Problem;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.body.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.github.javaparser.ParserConfiguration;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Locale;
import java.util.UUID;
import java.util.zip.ZipInputStream;

@Service
public class ScanService {
    private static final int MAX_ENTRIES = 5_000;
    private static final long MAX_TOTAL_BYTES = 50L * 1024 * 1024;
    private static final long MAX_ENTRY_BYTES = 5L * 1024 * 1024;

    private final ProjectRepository projectRepository;

    private static final Logger log = LoggerFactory.getLogger(ScanService.class);


    private final ScanGraphWriter graphWriter;
    private final JavaSourceExtractor sourceExtractor;

    public ScanService(
            ProjectRepository projectRepository,
           JavaSourceExtractor sourceExtractor,
            ScanGraphWriter graphWriter
    ) {
        this.projectRepository = projectRepository;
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
        graphWriter.createScan(projectId, scanId);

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


        } catch (IOException e) {
            throw new IllegalArgumentException("Could not read uploaded ZIP", e);
        }

        if (parsedJavaFiles == 0) {
            throw new IllegalArgumentException("ZIP contains no parseable Java files");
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
}