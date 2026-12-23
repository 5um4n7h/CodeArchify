package com.codearchify.service;

import com.codearchify.dto.ParsedModule;
import com.codearchify.dto.ParsedPackageInfo;
import com.codearchify.dto.ParsedType;
import com.github.javaparser.JavaParser;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModulithAnalyzerTest {
    private final JavaSourceExtractor extractor = new JavaSourceExtractor();
    private final ModulithAnalyzer analyzer = new ModulithAnalyzer();

    @Test
    void groupsPackagesAndFindsNamedInterfacesAllowedEdgesAndCycles() {
        List<ParsedType> types = new ArrayList<>();
        types.addAll(extract("package com.acme; import org.springframework.boot.autoconfigure.SpringBootApplication; "
                + "@SpringBootApplication class Application {}"));
        types.addAll(extract("package com.acme.orders; import com.acme.billing.BillingService; "
                + "public class OrderService { BillingService billing; }"));
        types.addAll(extract("package com.acme.orders.api; public interface OrdersApi {}"));
        types.addAll(extract("package com.acme.orders.internal; public class HiddenOrderService {}"));
        types.addAll(extract("package com.acme.billing; import com.acme.orders.api.OrdersApi; "
                + "import com.acme.orders.internal.HiddenOrderService; public class BillingService {}"));

        List<ParsedPackageInfo> packageInfos = List.of(
                packageInfo("@ApplicationModule(allowedDependencies = {\"orders::api\"}) package com.acme.billing;"),
                packageInfo("@NamedInterface(\"api\") package com.acme.orders.api;")
        );

        List<ParsedModule> modules = analyzer.analyze("scan-1", types, packageInfos).modules();

        ParsedModule billing = modules.stream().filter(module -> module.name().equals("billing")).findFirst().orElseThrow();
        ParsedModule orders = modules.stream().filter(module -> module.name().equals("orders")).findFirst().orElseThrow();
        assertTrue(billing.packageNames().contains("com.acme.billing"));
        assertTrue(orders.packageNames().contains("com.acme.orders.api"));
        assertEquals(List.of("api"), orders.namedInterfaces());
        assertTrue(billing.dependencies().contains("orders"));
        assertFalse(billing.violations().stream().anyMatch(value -> value.contains("not in allowedDependencies")));
        assertTrue(billing.violations().stream().anyMatch(value -> value.contains("internal package")));
        assertTrue(billing.violations().stream().anyMatch(value -> value.contains("Circular module dependency")));
        assertFalse(orders.dependencyIds().isEmpty());
    }

    private List<ParsedType> extract(String source) {
        var result = new JavaParser().parse(source);
        return extractor.extract(result.getResult().orElseThrow(), "src/main/java/Sample.java");
    }

    private ParsedPackageInfo packageInfo(String source) {
        var result = new JavaParser().parse(source);
        return extractor.extractPackageInfo(result.getResult().orElseThrow());
    }
}
