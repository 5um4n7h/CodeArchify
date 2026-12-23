package com.codearchify.service;

import com.codearchify.dto.ParsedAnnotation;
import com.codearchify.dto.ParsedModule;
import com.codearchify.dto.ParsedPackageInfo;
import com.codearchify.dto.ParsedType;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

@Component
public class ModulithAnalyzer {
    private static final String APPLICATION_MODULE = "ApplicationModule";
    private static final String NAMED_INTERFACE = "NamedInterface";

    public Analysis analyze(String scanId, List<ParsedType> types, List<ParsedPackageInfo> packageInfos) {
        Set<String> packages = types.stream()
                .map(ParsedType::packageName)
                .filter(name -> name != null && !name.isBlank())
                .collect(Collectors.toCollection(TreeSet::new));

        Map<String, ParsedPackageInfo> infoByPackage = packageInfos.stream()
                .collect(Collectors.toMap(ParsedPackageInfo::packageName, info -> info, (left, right) -> left));
        String basePackage = findApplicationBase(types, packages);
        Map<String, ModuleBuilder> modulesByBase = discoverModules(basePackage, packages, infoByPackage);
        List<ModuleBuilder> candidateModules = modulesByBase.values().stream()
                .sorted(Comparator.comparingInt((ModuleBuilder module) -> module.basePackage.length()).reversed())
                .toList();
        Map<String, String> moduleByPackage = new LinkedHashMap<>();
        for (String packageName : packages) {
            ModuleBuilder owner = candidateModules.stream()
                    .filter(module -> isWithin(packageName, module.basePackage))
                    .findFirst().orElse(null);
            if (owner == null) {
                owner = modulesByBase.computeIfAbsent(packageName,
                        ignored -> new ModuleBuilder(packageName, simpleName(packageName), "INFERRED"));
            }
            owner.packages.add(packageName);
            moduleByPackage.put(packageName, owner.basePackage);
        }

        addDependencies(types, moduleByPackage, modulesByBase);
        addBoundaryViolations(moduleByPackage, modulesByBase);
        addCycleViolations(modulesByBase);

        List<ParsedModule> modules = modulesByBase.values().stream()
                .sorted(Comparator.comparing(module -> module.name.toLowerCase(Locale.ROOT)))
                .map(module -> new ParsedModule(
                        scanId + ":module:" + module.basePackage,
                        module.name,
                        module.basePackage,
                        module.detection,
                        module.moduleType,
                        List.copyOf(module.packages),
                        List.copyOf(module.namedInterfaces),
                        List.copyOf(module.allowedDependencies),
                        List.copyOf(module.dependencies),
                        module.dependencyBases.stream().map(base -> scanId + ":module:" + base).toList(),
                        List.copyOf(module.violations)
                ))
                .toList();

        Map<String, String> moduleIdByPackage = new LinkedHashMap<>();
        for (ParsedModule module : modules) {
            for (String packageName : module.packageNames()) {
                moduleIdByPackage.put(packageName, module.moduleId());
            }
        }
        return new Analysis(modules, moduleIdByPackage, basePackage);
    }

    private String findApplicationBase(List<ParsedType> types, Set<String> packages) {
        List<String> applicationPackages = types.stream()
                .filter(type -> type.annotations().stream().map(ModulithAnalyzer::simpleAnnotationName)
                        .anyMatch(name -> Set.of("SpringBootApplication", "SpringBootConfiguration", "Modulithic").contains(name)))
                .map(ParsedType::packageName)
                .filter(name -> name != null && !name.isBlank())
                .distinct()
                .sorted(Comparator.comparingInt(String::length))
                .toList();
        if (!applicationPackages.isEmpty()) {
            return commonPackage(applicationPackages);
        }
        return commonPackage(new ArrayList<>(packages));
    }

    private String commonPackage(List<String> values) {
        if (values.isEmpty()) return "";
        String common = values.getFirst();
        for (String value : values) {
            while (!value.equals(common) && !value.startsWith(common + ".")) {
                int dot = common.lastIndexOf('.');
                common = dot < 0 ? "" : common.substring(0, dot);
            }
            if (common.isEmpty()) return "";
        }
        return common;
    }

    private Map<String, ModuleBuilder> discoverModules(
            String basePackage,
            Set<String> packages,
            Map<String, ParsedPackageInfo> infoByPackage
    ) {
        Map<String, ModuleBuilder> modules = new LinkedHashMap<>();
        for (String packageName : packages) {
            if (!basePackage.isBlank() && !isWithin(packageName, basePackage)) continue;
            String relative = basePackage.isBlank() ? packageName : packageName.equals(basePackage)
                    ? "" : packageName.substring(basePackage.length() + 1);
            if (relative.isEmpty()) {
                modules.putIfAbsent(packageName, new ModuleBuilder(packageName, "application", "INFERRED"));
                continue;
            }
            String root = basePackage.isBlank()
                    ? relative.split("\\.")[0]
                    : basePackage + "." + relative.split("\\.")[0];
            modules.putIfAbsent(root, new ModuleBuilder(root, simpleName(root), "INFERRED"));
        }

        for (ParsedPackageInfo info : infoByPackage.values()) {
            for (ParsedAnnotation annotation : info.annotations()) {
                String simpleName = simpleAnnotationName(annotation.name());
                if (APPLICATION_MODULE.equals(simpleName)) {
                    String configuredName = first(annotation.attributes(), "name");
                    ModuleBuilder module = modules.computeIfAbsent(info.packageName(),
                            root -> new ModuleBuilder(root, configuredName == null ? simpleName(root) : configuredName, "ANNOTATED"));
                    module.detection = "ANNOTATED";
                    if (configuredName != null) module.name = configuredName;
                    String configuredType = first(annotation.attributes(), "type");
                    if (configuredType != null) module.moduleType = simpleAnnotationName(configuredType);
                    module.allowedDependencies.addAll(splitList(annotation.attributes().get("allowedDependencies")));
                } else if (NAMED_INTERFACE.equals(simpleName)) {
                    modules.values().stream()
                            .filter(module -> isWithin(info.packageName(), module.basePackage))
                            .max(Comparator.comparingInt(module -> module.basePackage.length()))
                            .ifPresent(module -> {
                                String name = first(annotation.attributes(), "value");
                                module.namedInterfaces.add(name == null ? info.packageName() : name);
                                module.namedInterfacePackages.add(info.packageName());
                            });
                }
            }
        }
        return modules;
    }

    private void addDependencies(List<ParsedType> types, Map<String, String> moduleByPackage,
                                 Map<String, ModuleBuilder> modules) {
        List<String> packageNames = moduleByPackage.keySet().stream()
                .sorted(Comparator.comparingInt(String::length).reversed()).toList();
        for (ParsedType type : types) {
            String sourceBase = moduleByPackage.get(type.packageName());
            if (sourceBase == null) continue;
            for (String imported : type.imports()) {
                String importedName = imported.endsWith(".*") ? imported.substring(0, imported.length() - 2) : imported;
                String targetPackage = packageNames.stream()
                        .filter(name -> importedName.equals(name) || importedName.startsWith(name + "."))
                        .findFirst().orElse(null);
                if (targetPackage == null) continue;
                String targetBase = moduleByPackage.get(targetPackage);
                if (targetBase != null && !targetBase.equals(sourceBase)) {
                    modules.get(sourceBase).dependencies.add(modules.get(targetBase).name);
                    modules.get(sourceBase).dependencyBases.add(targetBase);
                    modules.get(sourceBase).importedPackagesByTargetModule
                            .computeIfAbsent(targetBase, ignored -> new LinkedHashSet<>()).add(targetPackage);
                }
            }
        }
    }

    private void addBoundaryViolations(Map<String, String> moduleByPackage, Map<String, ModuleBuilder> modules) {
        for (ModuleBuilder source : modules.values()) {
            if (source.allowedDependencies.isEmpty()) continue;
            for (String dependencyBase : source.dependencyBases) {
                ModuleBuilder target = modules.get(dependencyBase);
                if (target == null) continue;
                boolean allowed = source.allowedDependencies.stream().anyMatch(value ->
                        value.equals(target.name)
                                || value.equals(target.basePackage)
                                || (value.startsWith(target.name + "::")
                                && target.namedInterfaces.contains(value.substring(value.indexOf("::") + 2)))
                );
                if (!allowed) {
                    source.violations.add("Dependency on '" + target.name + "' is not in allowedDependencies");
                }
            }
        }

        for (ModuleBuilder source : modules.values()) {
            for (Map.Entry<String, Set<String>> dependency : source.importedPackagesByTargetModule.entrySet()) {
                ModuleBuilder target = modules.get(dependency.getKey());
                if (target == null) continue;
                for (String targetPackage : dependency.getValue()) {
                    boolean exposed = "OPEN".equals(target.moduleType)
                            || targetPackage.equals(target.basePackage)
                            || target.namedInterfacePackages.stream().anyMatch(api -> isWithin(targetPackage, api));
                    if (!exposed) {
                        source.violations.add("Dependency reaches internal package '" + targetPackage + "'");
                    }
                }
            }
        }
    }

    private void addCycleViolations(Map<String, ModuleBuilder> modules) {
        Map<String, Integer> indexes = new LinkedHashMap<>();
        Map<String, Integer> lowLinks = new LinkedHashMap<>();
        Deque<String> stack = new ArrayDeque<>();
        Set<String> onStack = new LinkedHashSet<>();
        int[] nextIndex = {0};
        for (ModuleBuilder module : modules.values()) {
            if (!indexes.containsKey(module.basePackage)) {
                connectModule(module, modules, indexes, lowLinks, stack, onStack, nextIndex);
            }
        }
    }

    private void connectModule(ModuleBuilder module, Map<String, ModuleBuilder> modules,
                               Map<String, Integer> indexes, Map<String, Integer> lowLinks,
                               Deque<String> stack, Set<String> onStack, int[] nextIndex) {
        String basePackage = module.basePackage;
        indexes.put(basePackage, nextIndex[0]);
        lowLinks.put(basePackage, nextIndex[0]++);
        stack.push(basePackage);
        onStack.add(basePackage);

        for (String dependency : module.dependencyBases) {
            ModuleBuilder target = modules.get(dependency);
            if (target == null) continue;
            if (!indexes.containsKey(dependency)) {
                connectModule(target, modules, indexes, lowLinks, stack, onStack, nextIndex);
                lowLinks.put(basePackage, Math.min(lowLinks.get(basePackage), lowLinks.get(dependency)));
            } else if (onStack.contains(dependency)) {
                lowLinks.put(basePackage, Math.min(lowLinks.get(basePackage), indexes.get(dependency)));
            }
        }

        if (lowLinks.get(basePackage).equals(indexes.get(basePackage))) {
            List<ModuleBuilder> component = new ArrayList<>();
            String member;
            do {
                member = stack.pop();
                onStack.remove(member);
                component.add(modules.get(member));
            } while (!member.equals(basePackage));

            boolean selfCycle = component.size() == 1
                    && component.getFirst().dependencyBases.contains(component.getFirst().basePackage);
            if (component.size() > 1 || selfCycle) {
                String members = component.stream().map(item -> item.name).sorted().collect(Collectors.joining(", "));
                String finding = "Circular module dependency: " + members;
                component.forEach(item -> item.violations.add(finding));
            }
        }
    }

    private static String simpleAnnotationName(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? name : name.substring(dot + 1);
    }

    private static String simpleName(String packageName) {
        int dot = packageName.lastIndexOf('.');
        return dot < 0 ? packageName : packageName.substring(dot + 1);
    }

    private static boolean isWithin(String packageName, String root) {
        return packageName.equals(root) || packageName.startsWith(root + ".");
    }

    private static String first(Map<String, String> attributes, String key) {
        String value = attributes.get(key);
        return value == null || value.isBlank() ? null : value;
    }

    private static List<String> splitList(String value) {
        if (value == null || value.isBlank()) return List.of();
        String clean = value.replace("{", "").replace("}", "");
        return java.util.Arrays.stream(clean.split(",")).map(String::trim).filter(item -> !item.isBlank()).toList();
    }

    public record Analysis(List<ParsedModule> modules, Map<String, String> moduleIdByPackage, String basePackage) {
    }

    private static final class ModuleBuilder {
        private final String basePackage;
        private String name;
        private String detection;
        private String moduleType = "CLOSED";
        private final Set<String> packages = new TreeSet<>();
        private final Set<String> namedInterfaces = new TreeSet<>();
        private final Set<String> namedInterfacePackages = new LinkedHashSet<>();
        private final Set<String> allowedDependencies = new TreeSet<>();
        private final Set<String> dependencies = new TreeSet<>();
        private final Set<String> dependencyBases = new TreeSet<>();
        private final Map<String, Set<String>> importedPackagesByTargetModule = new LinkedHashMap<>();
        private final Set<String> violations = new TreeSet<>();

        private ModuleBuilder(String basePackage, String name, String detection) {
            this.basePackage = basePackage;
            this.name = name;
            this.detection = detection;
        }
    }

}



