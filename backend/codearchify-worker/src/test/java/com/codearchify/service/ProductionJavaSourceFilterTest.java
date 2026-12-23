package com.codearchify.service;

import org.junit.jupiter.api.Test;

import java.util.zip.ZipEntry;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProductionJavaSourceFilterTest {
    private final ProductionJavaSourceFilter filter = new ProductionJavaSourceFilter();

    @Test
    void includesProductionSourcesWithOrWithoutProjectRoot() {
        assertTrue(filter.isProductionJava(new ZipEntry("demo/src/main/java/com/acme/App.java")));
        assertTrue(filter.isProductionJava(new ZipEntry("src/main/java/com/acme/App.java")));
    }

    @Test
    void excludesMavenAndGradleTestSourceSets() {
        assertFalse(filter.isProductionJava(new ZipEntry("demo/src/test/java/com/acme/AppTest.java")));
        assertFalse(filter.isProductionJava(new ZipEntry("demo/src/testFixtures/java/com/acme/Fixture.java")));
        assertFalse(filter.isProductionJava(new ZipEntry("demo/src/integrationTest/java/com/acme/IT.java")));
        assertFalse(filter.isProductionJava(new ZipEntry("tests/com/acme/AppTest.java")));
    }

    @Test
    void onlyAcceptsJavaFilesAndRejectsDirectoryEntries() {
        assertFalse(filter.isProductionJava(new ZipEntry("src/main/resources/application.yml")));
        assertFalse(filter.isProductionJava(new ZipEntry("src/main/java/")));
    }
}
