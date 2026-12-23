package com.codearchify.service;

import com.codearchify.config.ScanProperties;
import com.codearchify.dto.ParsedPackageInfo;
import com.codearchify.dto.ParsedType;
import com.codearchify.dto.ScanProgressEvent;
import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.Problem;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Processes uploaded Java ZIP archives asynchronously and emits progress events.
 */
@Service
public class ScanAsyncWorker {
    private static final Pattern PACKAGE_PATTERN = Pattern.compile("^\\s*package\\s+([\\w.]+)\\s*;", Pattern.MULTILINE);
    private static final Logger log = LoggerFactory.getLogger(ScanAsyncWorker.class);

    private final JavaSourceExtractor sourceExtractor;
    private final ScanGraphWriter graphWriter;
    private final ScanProgressPublisher progressService;
    private final ScanProperties scanProperties;
    private final MeterRegistry meterRegistry;
    private final ProductionJavaSourceFilter productionJavaSourceFilter;
    private final ModulithAnalyzer modulithAnalyzer;

    public ScanAsyncWorker(
            JavaSourceExtractor sourceExtractor,
            ScanGraphWriter graphWriter,
            ScanProgressPublisher progressService,
            ScanProperties scanProperties,
            MeterRegistry meterRegistry,
            ProductionJavaSourceFilter productionJavaSourceFilter,
            ModulithAnalyzer modulithAnalyzer
    ) {
        this.sourceExtractor = sourceExtractor;
        this.graphWriter = graphWriter;
        this.progressService = progressService;
        this.scanProperties = scanProperties;
        this.meterRegistry = meterRegistry;
        this.productionJavaSourceFilter = productionJavaSourceFilter;
        this.modulithAnalyzer = modulithAnalyzer;
    }

    @Async
    public void processScan(String projectId, String scanId, Path zipPath) {
        long scanStartedAt = System.nanoTime();
        int totalJavaFiles = 0;
        int parsedJavaFiles = 0;
        Path tempSourceDir = null;

        MDC.put("scanId", scanId);
        MDC.put("projectId", projectId);
        try {
            long archiveBytes = Files.size(zipPath);
            log.info("Scan worker started: archiveBytes={}, maxEntries={}, maxEntryBytes={}, maxTotalBytes={}",
                    archiveBytes, scanProperties.getMaxEntries(), scanProperties.getMaxEntryBytes(),
                    scanProperties.getMaxTotalBytes());
            progressService.sendProgress(new ScanProgressEvent(
                    scanId, "RUNNING", 0, 0, 0, null
            ));
            tempSourceDir = Files.createTempDirectory("codearchify-scan-" + scanId);
            int entries = 0;
            long totalBytes = 0;
            byte[] buffer = new byte[8192];
            List<JavaSourceEntry> javaSources = new ArrayList<>();
            List<ParsedPackageInfo> packageInfos = new ArrayList<>();
            Set<Path> sourceRoots = new LinkedHashSet<>();

            long extractStartedAt = System.nanoTime();
            Timer.Sample extractSample = Timer.start(meterRegistry);
            try (var zip = new ZipInputStream(Files.newInputStream(zipPath))) {
                ZipEntry entry = zip.getNextEntry();

                while (entry != null) {
                    if (++entries > scanProperties.getMaxEntries()) {
                        throw new IllegalArgumentException("ZIP contains too many entries");
                    }

                    boolean isJava = productionJavaSourceFilter.isProductionJava(entry);
                    ByteArrayOutputStream source = isJava ? new ByteArrayOutputStream() : null;
                    long entryBytes = 0;
                    int read;

                    while ((read = zip.read(buffer)) != -1) {
                        entryBytes += read;
                        totalBytes += read;

                        if (entryBytes > scanProperties.getMaxEntryBytes() || totalBytes > scanProperties.getMaxTotalBytes()) {
                            throw new IllegalArgumentException("ZIP expanded size exceeds the limit");
                        }

                        if (source != null) {
                            source.write(buffer, 0, read);
                        }
                    }

                    if (source != null) {
                        String normalizedEntryName = entry.getName().replace('\\', '/');
                        String sourceCode = source.toString(StandardCharsets.UTF_8);
                        if (normalizedEntryName.endsWith("/package-info.java")
                                || normalizedEntryName.equalsIgnoreCase("package-info.java")) {
                            var packageInfoResult = new JavaParser(new ParserConfiguration()
                                    .setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
                                    .parse(sourceCode);
                            packageInfoResult.getResult()
                                    .ifPresent(unit -> packageInfos.add(sourceExtractor.extractPackageInfo(unit)));
                            if (!packageInfoResult.isSuccessful()) {
                                log.warn("Could not read package metadata from {}", normalizedEntryName);
                            }
                        }
                        Path extractedFile = resolveSafePath(tempSourceDir, normalizedEntryName);
                        if (extractedFile != null) {
                            Files.createDirectories(extractedFile.getParent());
                            Files.writeString(extractedFile, sourceCode, StandardCharsets.UTF_8);
                            detectSourceRoot(tempSourceDir, extractedFile, sourceCode, sourceRoots);
                        }
                        javaSources.add(new JavaSourceEntry(normalizedEntryName, sourceCode));
                    }

                    zip.closeEntry();
                    entry = zip.getNextEntry();
                }
            } finally {
                extractSample.stop(meterRegistry.timer("scan.extract.duration"));
            }

            totalJavaFiles = javaSources.size();
            log.info("ZIP extraction complete: entries={}, javaFiles={}, expandedBytes={}, sourceRoots={}, elapsedMs={}",
                    entries, totalJavaFiles, totalBytes, sourceRoots.size(),
                    (System.nanoTime() - extractStartedAt) / 1_000_000);
            if (totalJavaFiles == 0) {
                throw new IllegalArgumentException("ZIP contains no parseable Java files");
            }

            progressService.sendProgress(new ScanProgressEvent(
                    scanId, "RUNNING", 0, totalJavaFiles, 0, null
            ));

            JavaSymbolSolver symbolSolver = buildSymbolSolver(tempSourceDir, sourceRoots);
            AtomicInteger skippedFiles = new AtomicInteger(0);
            long parseStartedAt = System.nanoTime();
            Timer.Sample parseSample = Timer.start(meterRegistry);
            List<List<ParsedType>> parsedFiles;
            try {
                parsedFiles = parseInParallel(javaSources, symbolSolver, skippedFiles);
            } finally {
                parseSample.stop(meterRegistry.timer("scan.parse.duration"));
            }
            List<ParsedType> allTypes = parsedFiles.stream()
                    .flatMap(List::stream)
                    .toList();
            ModulithAnalyzer.Analysis modulithAnalysis = modulithAnalyzer.analyze(scanId, allTypes, packageInfos);
            log.info("Java parsing complete: totalFiles={}, parsedFiles={}, skippedFiles={}, types={}, elapsedMs={}",
                    totalJavaFiles, totalJavaFiles - skippedFiles.get(), skippedFiles.get(), allTypes.size(),
                    (System.nanoTime() - parseStartedAt) / 1_000_000);

            if (skippedFiles.get() > 0) {
                meterRegistry.counter("scan.files.skipped").increment(skippedFiles.get());
            }

            parsedJavaFiles = totalJavaFiles - skippedFiles.get();
            if (parsedJavaFiles == 0) {
                throw new IllegalArgumentException("Could not parse any Java files in the ZIP archive");
            }
            if (skippedFiles.get() > 0) {
                log.warn("Scan completed parsing with {} skipped file(s) out of {}", skippedFiles.get(), totalJavaFiles);
            }

            Timer.Sample writeSample = Timer.start(meterRegistry);
            long writeStartedAt = System.nanoTime();
            try {
                log.info("Starting graph persistence: parsedFiles={}, types={}", parsedJavaFiles, allTypes.size());
                graphWriter.writeTypes(scanId, allTypes, modulithAnalysis.modules());
                progressService.sendProgress(new ScanProgressEvent(
                        scanId, "RUNNING", parsedJavaFiles, totalJavaFiles, 100, null
                ));
                graphWriter.completeScan(scanId, parsedJavaFiles);
                log.info("Graph persistence and completion status update finished: elapsedMs={}",
                        (System.nanoTime() - writeStartedAt) / 1_000_000);
            } finally {
                writeSample.stop(meterRegistry.timer("scan.graph.write.duration"));
            }

            meterRegistry.counter("scan.completed").increment();
            progressService.sendProgress(new ScanProgressEvent(
                    scanId, "COMPLETED", parsedJavaFiles, totalJavaFiles, 100, null
            ));
            log.info("Scan completed successfully: parsedFiles={}, totalFiles={}, elapsedMs={}",
                    parsedJavaFiles, totalJavaFiles, (System.nanoTime() - scanStartedAt) / 1_000_000);
        } catch (Exception e) {
            meterRegistry.counter("scan.failed").increment();
            log.error("Scan failed: extractedJavaFiles={}, parsedJavaFiles={}, elapsedMs={}",
                    totalJavaFiles, parsedJavaFiles, (System.nanoTime() - scanStartedAt) / 1_000_000, e);
            String message = e.getMessage() != null ? e.getMessage() : "Scan failed";
            try {
                graphWriter.failScan(scanId, message);
                log.info("Persisted failed scan status");
            } catch (Exception statusException) {
                log.error("Could not persist failed scan status", statusException);
                e.addSuppressed(statusException);
            }
            int percentage = totalJavaFiles > 0 ? (parsedJavaFiles * 100) / totalJavaFiles : 0;
            progressService.sendProgress(new ScanProgressEvent(
                    scanId, "FAILED", parsedJavaFiles, totalJavaFiles, percentage, message
            ));
        } finally {
            deleteQuietly(zipPath);
            deleteDirectoryQuietly(tempSourceDir);
            log.info("Scan worker cleanup finished: elapsedMs={}", (System.nanoTime() - scanStartedAt) / 1_000_000);
            MDC.remove("scanId");
            MDC.remove("projectId");
        }
    }

    private Path resolveSafePath(Path baseDir, String entryName) {
        Path normalizedBase = baseDir.toAbsolutePath().normalize();
        Path resolved = normalizedBase.resolve(entryName).normalize();
        if (!resolved.startsWith(normalizedBase) || resolved.equals(normalizedBase)) {
            return null;
        }
        return resolved;
    }

    private void detectSourceRoot(Path tempSourceDir, Path extractedFile, String sourceCode, Set<Path> sourceRoots) {
        if (sourceRoots.size() >= scanProperties.getMaxSourceRoots()) {
            return;
        }
        Matcher matcher = PACKAGE_PATTERN.matcher(sourceCode);
        Path dir = extractedFile.getParent();
        if (dir == null) {
            return;
        }
        if (matcher.find()) {
            String[] pkgParts = matcher.group(1).split("\\.");
            Path candidate = dir;
            boolean matched = true;
            for (int i = pkgParts.length - 1; i >= 0; i--) {
                Path fileName = candidate.getFileName();
                if (fileName == null || !fileName.toString().equals(pkgParts[i])) {
                    matched = false;
                    break;
                }
                candidate = candidate.getParent();
                if (candidate == null) {
                    matched = false;
                    break;
                }
            }
            if (matched && candidate.startsWith(tempSourceDir)) {
                sourceRoots.add(candidate);
            }
        }
    }

    private JavaSymbolSolver buildSymbolSolver(Path tempSourceDir, Set<Path> sourceRoots) {
        CombinedTypeSolver combinedTypeSolver = new CombinedTypeSolver();
        combinedTypeSolver.add(new ReflectionTypeSolver(false));
        if (sourceRoots.isEmpty()) {
            combinedTypeSolver.add(new JavaParserTypeSolver(tempSourceDir));
        } else {
            for (Path root : sourceRoots) {
                if (Files.isDirectory(root)) {
                    combinedTypeSolver.add(new JavaParserTypeSolver(root));
                }
            }
        }
        log.info("Configured JavaSymbolSolver with {} source root(s)", sourceRoots.isEmpty() ? 1 : sourceRoots.size());
        return new JavaSymbolSolver(combinedTypeSolver);
    }

    private List<List<ParsedType>> parseInParallel(
            List<JavaSourceEntry> javaSources,
            JavaSymbolSolver symbolSolver,
            AtomicInteger skippedFiles
    ) {
        int concurrency = resolveParseConcurrency();
        BlockingQueue<JavaParser> parserPool = new ArrayBlockingQueue<>(concurrency);
        for (int i = 0; i < concurrency; i++) {
            parserPool.add(new JavaParser(
                    new ParserConfiguration()
                            .setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE)
                            .setAttributeComments(false)
                            .setSymbolResolver(symbolSolver)
            ));
        }
        log.info("Starting Java parsing: files={}, concurrency={}, availableProcessors={}",
                javaSources.size(), concurrency, Runtime.getRuntime().availableProcessors());

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<CompletableFuture<List<ParsedType>>> futures = javaSources.stream()
                    .map(entry -> CompletableFuture.supplyAsync(() -> {
                        JavaParser parser = null;
                        try {
                            parser = parserPool.take();
                            return parseSingleFile(parser, entry, skippedFiles);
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

    private List<ParsedType> parseSingleFile(JavaParser parser, JavaSourceEntry entry, AtomicInteger skippedFiles) {
        try {
            var result = parser.parse(entry.sourceCode());
            if (!result.isSuccessful() || result.getResult().isEmpty()) {
                String details = result.getProblems().stream()
                        .map(Problem::getVerboseMessage)
                        .collect(Collectors.joining("; "));
                log.warn("Skipping unparseable Java file {}: {}", entry.entryName(), details);
                skippedFiles.incrementAndGet();
                return List.of();
            }

            var compilationUnit = result.getResult().get();
            return sourceExtractor.extract(compilationUnit, entry.entryName());
        } catch (Exception e) {
            log.warn("Skipping Java file {} due to parse/extract error: {}", entry.entryName(), e.getMessage());
            log.debug("Java file parse/extract failure details: {}", entry.entryName(), e);
            skippedFiles.incrementAndGet();
            return List.of();
        }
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
        return Math.max(2, Math.min(cores, scanProperties.getMaxParseThreads()));
    }

    private void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.warn("Could not delete temporary scan file: {}", e.toString());
        }
    }

    private void deleteDirectoryQuietly(Path directory) {
        if (directory == null || !Files.exists(directory)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(directory)) {
            walk.sorted(Comparator.reverseOrder()).forEach(this::deleteQuietly);
        } catch (IOException e) {
            log.warn("Could not clean up temporary scan directory: {}", e.toString());
        }
    }

    private record JavaSourceEntry(String entryName, String sourceCode) {
    }

}
