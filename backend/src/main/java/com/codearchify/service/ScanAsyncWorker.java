package com.codearchify.service;

import com.codearchify.dto.ParsedType;
import com.codearchify.service.ScanProgressService.ScanProgressEvent;
import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.Problem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/**
 * Processes uploaded Java ZIP archives asynchronously and emits progress events.
 */
@Service
public class ScanAsyncWorker {
    private static final int MAX_ENTRIES = 5_000;
    private static final long MAX_TOTAL_BYTES = 50L * 1024 * 1024;
    private static final long MAX_ENTRY_BYTES = 5L * 1024 * 1024;
    private static final int MAX_PARSE_THREADS = 5;
    private static final Logger log = LoggerFactory.getLogger(ScanAsyncWorker.class);

    private final JavaSourceExtractor sourceExtractor;
    private final ScanGraphWriter graphWriter;
    private final ScanProgressService progressService;

    public ScanAsyncWorker(
            JavaSourceExtractor sourceExtractor,
            ScanGraphWriter graphWriter,
            ScanProgressService progressService
    ) {
        this.sourceExtractor = sourceExtractor;
        this.graphWriter = graphWriter;
        this.progressService = progressService;
    }

    @Async
    public void processScan(String projectId, String scanId, Path zipPath) {
        int totalJavaFiles = 0;
        int parsedJavaFiles = 0;

        try {
            int entries = 0;
            long totalBytes = 0;
            byte[] buffer = new byte[8192];
            List<JavaSourceEntry> javaSources = new ArrayList<>();

            try (var zip = new ZipInputStream(Files.newInputStream(zipPath))) {
                ZipEntry entry = zip.getNextEntry();

                while (entry != null) {
                    if (++entries > MAX_ENTRIES) {
                        throw new IllegalArgumentException("ZIP contains too many entries");
                    }

                    boolean isJava = isJavaEntry(entry);
                    ByteArrayOutputStream source = isJava ? new ByteArrayOutputStream() : null;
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
                        javaSources.add(new JavaSourceEntry(
                                entry.getName(),
                                source.toString(StandardCharsets.UTF_8)
                        ));
                    }

                    zip.closeEntry();
                    entry = zip.getNextEntry();
                }
            }

            totalJavaFiles = javaSources.size();
            if (totalJavaFiles == 0) {
                throw new IllegalArgumentException("ZIP contains no parseable Java files");
            }

            progressService.sendProgress(new ScanProgressEvent(
                    scanId, "RUNNING", 0, totalJavaFiles, 0, null
            ));

            List<List<ParsedType>> parsedFiles = parseInParallel(javaSources);
            List<ParsedType> allTypes = parsedFiles.stream()
                    .flatMap(List::stream)
                    .toList();

            parsedJavaFiles = parsedFiles.size();
            graphWriter.writeTypes(scanId, allTypes);

            progressService.sendProgress(new ScanProgressEvent(
                    scanId, "RUNNING", parsedJavaFiles, totalJavaFiles, 100, null
            ));

            graphWriter.completeScan(scanId, parsedJavaFiles);
            progressService.sendProgress(new ScanProgressEvent(
                    scanId, "COMPLETED", parsedJavaFiles, totalJavaFiles, 100, null
            ));
        } catch (Exception e) {
            log.warn("Scan {} failed: {}", scanId, e.getMessage());
            String message = e.getMessage() != null ? e.getMessage() : "Scan failed";
            graphWriter.failScan(scanId, message);
            int percentage = totalJavaFiles > 0 ? (parsedJavaFiles * 100) / totalJavaFiles : 0;
            progressService.sendProgress(new ScanProgressEvent(
                    scanId, "FAILED", parsedJavaFiles, totalJavaFiles, percentage, message
            ));
        } finally {
            try {
                Files.deleteIfExists(zipPath);
            } catch (IOException e) {
                log.warn("Could not delete temp scan file {}: {}", zipPath, e.getMessage());
            }
        }
    }

    private int countJavaEntries(Path zipPath) throws IOException {
        try (var zipFile = new ZipFile(zipPath.toFile())) {
            int count = 0;
            var entries = zipFile.entries();
            while (entries.hasMoreElements()) {
                if (isJavaEntry(entries.nextElement())) {
                    count++;
                }
            }
            return count;
        }
    }

    private List<List<ParsedType>> parseInParallel(List<JavaSourceEntry> javaSources) {
        int concurrency = resolveParseConcurrency();
        BlockingQueue<JavaParser> parserPool = new ArrayBlockingQueue<>(concurrency);
        for (int i = 0; i < concurrency; i++) {
            parserPool.add(new JavaParser(
                    new ParserConfiguration()
                            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
                            .setAttributeComments(false)
            ));
        }
        log.info("Parsing {} Java files with concurrency={}", javaSources.size(), concurrency);

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<CompletableFuture<List<ParsedType>>> futures = javaSources.stream()
                    .map(entry -> CompletableFuture.supplyAsync(() -> {
                        JavaParser parser = null;
                        try {
                            parser = parserPool.take();
                            return parseSingleFile(parser, entry);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException("Interrupted while parsing " + entry.entryName(), e);
                        } finally {
                            if (parser != null) {
                                parserPool.offer(parser);
                            }
                        }
                    }, executor))
                    .toList();

            return futures.stream()
                    .map(CompletableFuture::join)
                    .toList();
        }
    }

    private List<ParsedType> parseSingleFile(JavaParser parser, JavaSourceEntry entry) {
        var result = parser.parse(entry.sourceCode());
        if (!result.isSuccessful()) {
            String details = result.getProblems().stream()
                    .map(Problem::getVerboseMessage)
                    .collect(Collectors.joining(System.lineSeparator()));
            throw new IllegalArgumentException(
                    "Could not parse Java file " + entry.entryName() + ":" +
                            System.lineSeparator() + details
            );
        }

        var compilationUnit = result.getResult().orElseThrow();
        return sourceExtractor.extract(compilationUnit, entry.entryName());
    }

    private int resolveParseConcurrency() {
        Runtime rt = Runtime.getRuntime();
        long maxHeap = rt.maxMemory();
        long usedHeap = rt.totalMemory() - rt.freeMemory();
        double usedRatio = maxHeap > 0 ? (double) usedHeap / maxHeap : 0.0;

        if (usedRatio > 0.75) {
            return 1;
        }
        int cores = rt.availableProcessors();
        return Math.max(2, Math.min(cores, MAX_PARSE_THREADS));
    }

    private record JavaSourceEntry(String entryName, String sourceCode) {
    }

    private boolean isJavaEntry(ZipEntry entry) {
        return !entry.isDirectory()
                && entry.getName().toLowerCase(Locale.ROOT).endsWith(".java");
    }
}
