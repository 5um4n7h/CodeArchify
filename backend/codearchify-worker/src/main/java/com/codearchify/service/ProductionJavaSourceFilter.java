package com.codearchify.service;

import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;

@Component
public class ProductionJavaSourceFilter {
    private static final Set<String> TEST_SOURCE_SETS = Set.of(
            "test", "tests", "testfixtures", "test-fixtures", "integrationtest", "integration-test",
            "functionaltest", "functional-test", "androidtest", "android-test", "unittest", "unit-test", "it"
    );
    private static final Set<String> STANDALONE_TEST_ROOTS = Set.of(
            "test", "tests", "testfixtures", "test-fixtures", "integrationtest", "integration-test",
            "functionaltest", "functional-test", "androidtest", "android-test", "unittest", "unit-test", "it"
    );

    public boolean isProductionJava(ZipEntry entry) {
        return entry != null && !entry.isDirectory() && isProductionJavaPath(entry.getName());
    }

    public boolean isProductionJavaPath(String path) {
        if (path == null || !path.toLowerCase(Locale.ROOT).endsWith(".java")) return false;
        String[] parts = path.replace('\\', '/').split("/");
        int sourceRootIndex = -1;
        for (int i = 0; i < parts.length; i++) {
            if (parts[i].equalsIgnoreCase("src")) {
                sourceRootIndex = i;
                break;
            }
        }
        for (int i = 0; i < parts.length; i++) {
            String segment = parts[i].toLowerCase(Locale.ROOT);
            if ((segment.equals("target") || segment.equals("build") || segment.equals("out") || segment.equals(".gradle"))
                    && (sourceRootIndex < 0 || i < sourceRootIndex)) return false;
            if (segment.equals("src") && i + 1 < parts.length && isTestSourceSet(parts[i + 1].toLowerCase(Locale.ROOT))) {
                return false;
            }
            if (Set.of("generated-test-sources", "test-classes", "test-results").contains(segment)) return false;
        }
        // Also handle ZIPs containing a test source tree directly, optionally beneath one project-root folder.
        if (parts.length > 1 && STANDALONE_TEST_ROOTS.contains(parts[0].toLowerCase(Locale.ROOT))
                && !parts[1].equalsIgnoreCase("src")) return false;
        if (parts.length > 2 && STANDALONE_TEST_ROOTS.contains(parts[1].toLowerCase(Locale.ROOT))) return false;
        return true;
    }

    private boolean isTestSourceSet(String value) {
        return TEST_SOURCE_SETS.contains(value)
                || value.startsWith("test")
                || value.endsWith("test")
                || value.endsWith("-test");
    }
}

