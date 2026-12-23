package com.codearchify.service;

import com.codearchify.dto.ParsedMethod;
import com.codearchify.dto.ParsedAnnotation;
import com.codearchify.dto.ParsedPackageInfo;
import com.codearchify.dto.ParsedParameter;
import com.codearchify.dto.ParsedType;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.Type;
import com.github.javaparser.ast.type.TypeParameter;
import com.github.javaparser.resolution.declarations.ResolvedConstructorDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedMethodLikeDeclaration;
import com.github.javaparser.resolution.types.ResolvedType;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.stream.Collectors;

@Component
public class JavaSourceExtractor {

    private static final Set<String> PRIMITIVE_TYPES = Set.of(
            "boolean", "byte", "short", "int", "long", "float", "double", "char", "void"
    );

    private static final Set<String> JAVA_LANG_TYPES = Set.of(
            "Object", "String", "CharSequence", "StringBuilder", "StringBuffer",
            "Boolean", "Byte", "Short", "Integer", "Long", "Float", "Double", "Character", "Void", "Number",
            "Throwable", "Exception", "RuntimeException", "Error",
            "Class", "Enum", "Record", "Iterable", "Comparable", "Cloneable", "AutoCloseable", "Runnable", "Thread",
            "System", "Math", "Override", "Deprecated", "SuppressWarnings", "FunctionalInterface", "SafeVarargs"
    );

    public List<ParsedType> extract(CompilationUnit unit, String filePath) {
        String packageName = unit.getPackageDeclaration()
                .map(declaration -> declaration.getNameAsString())
                .orElse("");

        List<ParsedType> result = new ArrayList<>();

        List<String> imports = unit.getImports().stream()
                .filter(importDecl -> !importDecl.isAsterisk() && !importDecl.isStatic())
                .map(ImportDeclaration::getNameAsString)
                .toList();

        List<String> packageImports = unit.getImports().stream()
                .map(importDecl -> importDecl.getNameAsString()
                        + (importDecl.isAsterisk() ? ".*" : ""))
                .distinct()
                .toList();

        Map<String, String> staticImports = new HashMap<>();
        for (ImportDeclaration importDecl : unit.getImports()) {
            if (importDecl.isStatic() && !importDecl.isAsterisk()) {
                String fullName = importDecl.getNameAsString();
                int lastDot = fullName.lastIndexOf('.');
                if (lastDot > 0) {
                    staticImports.put(fullName.substring(lastDot + 1), fullName.substring(0, lastDot));
                }
            }
        }

        for (TypeDeclaration<?> type : unit.getTypes()) {
            collectType(type, packageName, "", filePath, imports, staticImports, Set.of(), result, packageImports);
        }

        return result;
    }

    public ParsedPackageInfo extractPackageInfo(CompilationUnit unit) {
        String packageName = unit.getPackageDeclaration()
                .map(declaration -> declaration.getNameAsString())
                .orElse("");
        List<ParsedAnnotation> annotations = unit.getPackageDeclaration()
                .map(declaration -> declaration.getAnnotations().stream()
                        .map(annotation -> new ParsedAnnotation(annotation.getNameAsString(), annotationAttributes(annotation)))
                        .toList())
                .orElse(List.of());
        return new ParsedPackageInfo(packageName, annotations);
    }

    private Map<String, String> annotationAttributes(AnnotationExpr annotation) {
        Map<String, String> attributes = new LinkedHashMap<>();
        if (annotation instanceof NormalAnnotationExpr normal) {
            normal.getPairs().forEach(pair -> attributes.put(pair.getNameAsString(), annotationValue(pair.getValue())));
        } else if (annotation instanceof SingleMemberAnnotationExpr single) {
            attributes.put("value", annotationValue(single.getMemberValue()));
        }
        return attributes;
    }

    private String annotationValue(Expression expression) {
        if (expression instanceof StringLiteralExpr literal) {
            return literal.asString();
        }
        if (expression instanceof ArrayInitializerExpr array) {
            return array.getValues().stream().map(this::annotationValue).collect(Collectors.joining(","));
        }
        return expression.toString().replace("\\\"", "\"");
    }

    private void collectType(
            TypeDeclaration<?> type,
            String packageName,
            String parentQualifiedName,
            String filePath,
            List<String> imports,
            Map<String, String> staticImports,
            Set<String> enclosingTypeParams,
            List<ParsedType> result,
            List<String> packageImports
    ) {
        String name = type.getNameAsString();

        String qualifiedName;
        if (!parentQualifiedName.isBlank()) {
            qualifiedName = parentQualifiedName + "." + name;
        } else if (!packageName.isBlank()) {
            qualifiedName = packageName + "." + name;
        } else {
            qualifiedName = name;
        }

        Set<String> typeParams = new HashSet<>(enclosingTypeParams);
        if (type instanceof ClassOrInterfaceDeclaration classDecl) {
            classDecl.getTypeParameters().stream().map(TypeParameter::getNameAsString).forEach(typeParams::add);
        } else if (type instanceof RecordDeclaration recordDecl) {
            recordDecl.getTypeParameters().stream().map(TypeParameter::getNameAsString).forEach(typeParams::add);
        }

        List<String> extendedTypes = new ArrayList<>();
        List<String> implementedTypes = new ArrayList<>();

        if (type instanceof ClassOrInterfaceDeclaration declaration) {
            extendedTypes = resolveTypeNames(declaration.getExtendedTypes(), packageName, imports, typeParams);
            implementedTypes = resolveTypeNames(declaration.getImplementedTypes(), packageName, imports, typeParams);
        } else if (type instanceof EnumDeclaration declaration) {
            implementedTypes = resolveTypeNames(declaration.getImplementedTypes(), packageName, imports, typeParams);
        } else if (type instanceof RecordDeclaration declaration) {
            implementedTypes = resolveTypeNames(declaration.getImplementedTypes(), packageName, imports, typeParams);
        }

        List<String> injectedTypes = new ArrayList<>();
        Map<String, String> fieldTypes = new HashMap<>();

        // Collect record components as fields/injected types.
        if (type instanceof RecordDeclaration recordDecl) {
            for (Parameter param : recordDecl.getParameters()) {
                collectTypeReferences(param.getType(), packageName, imports, typeParams, injectedTypes);
                String resolved = resolveAstType(param.getType(), packageName, imports, typeParams);
                if (resolved != null) {
                    fieldTypes.put(param.getNameAsString(), resolved);
                }
            }
        }

        for (BodyDeclaration<?> member : type.getMembers()) {
            if (member instanceof FieldDeclaration field) {
                for (VariableDeclarator variable : field.getVariables()) {
                    collectTypeReferences(variable.getType(), packageName, imports, typeParams, injectedTypes);
                    String resolved = resolveAstType(variable.getType(), packageName, imports, typeParams);
                    if (resolved != null) {
                        fieldTypes.put(variable.getNameAsString(), resolved);
                    }
                }
            } else if (member instanceof ConstructorDeclaration constructor) {
                for (Parameter param : constructor.getParameters()) {
                    collectTypeReferences(param.getType(), packageName, imports, typeParams, injectedTypes);
                }
            }
        }

        Set<String> declaredMethodNames = type.getMembers().stream()
                .filter(MethodDeclaration.class::isInstance)
                .map(MethodDeclaration.class::cast)
                .map(MethodDeclaration::getNameAsString)
                .collect(Collectors.toSet());

        List<ParsedMethod> methods = new ArrayList<>();

        for (BodyDeclaration<?> member : type.getMembers()) {
            if (member instanceof MethodDeclaration method) {
                Set<String> methodTypeParams = new HashSet<>(typeParams);
                method.getTypeParameters().stream().map(TypeParameter::getNameAsString).forEach(methodTypeParams::add);

                Map<String, String> localVarTypes = new HashMap<>(fieldTypes);
                addParameterTypes(method.getParameters(), packageName, imports, methodTypeParams, localVarTypes);

                List<ParsedParameter> parameters = extractParameters(method.getParameters());
                methods.add(new ParsedMethod(
                        method.getNameAsString(),
                        "METHOD",
                        method.getNameAsString() + "(" + parameterTypeSignature(parameters) + ")",
                        method.getTypeAsString(),
                        parameters,
                        lineOf(method),
                        endLineOf(method),
                        extractCalls(
                                method.getBody().orElse(null),
                                qualifiedName,
                                name,
                                packageName,
                                imports,
                                staticImports,
                                methodTypeParams,
                                extendedTypes,
                                declaredMethodNames,
                                fieldTypes,
                                localVarTypes
                        )
                ));
            } else if (member instanceof ConstructorDeclaration constructor) {
                Set<String> ctorTypeParams = new HashSet<>(typeParams);
                constructor.getTypeParameters().stream().map(TypeParameter::getNameAsString).forEach(ctorTypeParams::add);

                Map<String, String> localVarTypes = new HashMap<>(fieldTypes);
                addParameterTypes(constructor.getParameters(), packageName, imports, ctorTypeParams, localVarTypes);

                List<ParsedParameter> parameters = extractParameters(constructor.getParameters());
                methods.add(new ParsedMethod(
                        constructor.getNameAsString(),
                        "CONSTRUCTOR",
                        constructor.getNameAsString() + "(" + parameterTypeSignature(parameters) + ")",
                        "",
                        parameters,
                        lineOf(constructor),
                        endLineOf(constructor),
                        extractCalls(
                                constructor.getBody(),
                                qualifiedName,
                                name,
                                packageName,
                                imports,
                                staticImports,
                                ctorTypeParams,
                                extendedTypes,
                                declaredMethodNames,
                                fieldTypes,
                                localVarTypes
                        )
                ));
            }
        }

        result.add(new ParsedType(
                packageName,
                qualifiedName,
                name,
                typeKind(type),
                type.getAnnotations().stream().map(AnnotationExpr::getNameAsString).toList(),
                extendedTypes,
                implementedTypes,
                packageImports,
                injectedTypes.stream().distinct().toList(),
                filePath.replace('\\', '/'),
                lineOf(type),
                endLineOf(type),
                List.copyOf(methods)
        ));

        // Include nested class/interface/enum/record declarations.
        for (BodyDeclaration<?> member : type.getMembers()) {
            if (member instanceof TypeDeclaration<?> nestedType) {
                collectType(nestedType, packageName, qualifiedName, filePath, imports, staticImports, typeParams, result, packageImports);
            }
        }
    }

    private void addParameterTypes(
            NodeList<Parameter> parameters,
            String packageName,
            List<String> imports,
            Set<String> typeParams,
            Map<String, String> target
    ) {
        for (Parameter param : parameters) {
            String resolved = resolveAstType(param.getType(), packageName, imports, typeParams);
            if (resolved != null) {
                target.put(param.getNameAsString(), resolved);
            }
        }
    }

    private void collectTypeReferences(
            Type type,
            String packageName,
            List<String> imports,
            Set<String> typeParams,
            List<String> out
    ) {
        if (type == null || type.isPrimitiveType() || type.isVoidType() || type.isVarType() || type.isWildcardType()) {
            return;
        }
        if (type.isArrayType()) {
            collectTypeReferences(type.getElementType(), packageName, imports, typeParams, out);
            return;
        }
        if (type.isClassOrInterfaceType()) {
            ClassOrInterfaceType cit = type.asClassOrInterfaceType();
            String resolved = resolveClassOrInterfaceType(cit, packageName, imports, typeParams);
            if (resolved != null) {
                out.add(resolved);
            }
            cit.getTypeArguments().ifPresent(args ->
                    args.forEach(arg -> collectTypeReferences(arg, packageName, imports, typeParams, out))
            );
        }
    }

    private String resolveAstType(
            Type type,
            String packageName,
            List<String> imports,
            Set<String> typeParams
    ) {
        if (type == null || type.isPrimitiveType() || type.isVoidType() || type.isVarType() || type.isWildcardType()) {
            return null;
        }
        if (type.isArrayType()) {
            return resolveAstType(type.getElementType(), packageName, imports, typeParams);
        }
        if (type.isClassOrInterfaceType()) {
            return resolveClassOrInterfaceType(type.asClassOrInterfaceType(), packageName, imports, typeParams);
        }
        return null;
    }

    private String resolveClassOrInterfaceType(
            ClassOrInterfaceType cit,
            String packageName,
            List<String> imports,
            Set<String> typeParams
    ) {
        try {
            ResolvedType resolved = cit.resolve();
            if (resolved.isReferenceType()) {
                return resolved.asReferenceType().getQualifiedName();
            }
        } catch (Exception ignored) {
            // Fall back to AST/import resolution when symbol solver cannot resolve.
        }
        String raw = cit.getNameWithScope();
        if (typeParams.contains(raw)) {
            return null;
        }
        return resolveTypeName(raw, packageName, imports, typeParams);
    }

    private List<String> resolveTypeNames(
            NodeList<ClassOrInterfaceType> types,
            String packageName,
            List<String> imports,
            Set<String> typeParams
    ) {
        return types.stream()
                .map(type -> resolveClassOrInterfaceType(type, packageName, imports, typeParams))
                .filter(Objects::nonNull)
                .distinct()
                .toList();
    }

    private String resolveTypeName(
            String name,
            String packageName,
            List<String> imports,
            Set<String> typeParams
    ) {
        if (name == null || name.isBlank() || PRIMITIVE_TYPES.contains(name) || typeParams.contains(name)) {
            return null;
        }

        for (String importedType : imports) {
            String importedSimpleName = importedType.substring(importedType.lastIndexOf('.') + 1);

            if (name.equals(importedSimpleName)) {
                return importedType;
            }

            if (name.startsWith(importedSimpleName + ".")) {
                return importedType + name.substring(importedSimpleName.length());
            }
        }

        if (name.contains(".")) {
            return name;
        }

        if (JAVA_LANG_TYPES.contains(name)) {
            return "java.lang." + name;
        }

        return packageName.isBlank()
                ? name
                : packageName + "." + name;
    }

    private List<String> extractCalls(
            Node bodyNode,
            String currentTypeQualifiedName,
            String currentTypeSimpleName,
            String packageName,
            List<String> imports,
            Map<String, String> staticImports,
            Set<String> typeParams,
            List<String> extendedTypes,
            Set<String> declaredMethodNames,
            Map<String, String> fieldTypes,
            Map<String, String> localVarTypes
    ) {
        if (bodyNode == null) {
            return List.of();
        }

        Set<String> calls = new LinkedHashSet<>();
        walkBody(
                bodyNode,
                currentTypeQualifiedName,
                currentTypeSimpleName,
                packageName,
                imports,
                staticImports,
                typeParams,
                extendedTypes,
                declaredMethodNames,
                fieldTypes,
                localVarTypes,
                calls
        );
        return List.copyOf(calls);
    }

    private void walkBody(
            Node node,
            String currentTypeQualifiedName,
            String currentTypeSimpleName,
            String packageName,
            List<String> imports,
            Map<String, String> staticImports,
            Set<String> typeParams,
            List<String> extendedTypes,
            Set<String> declaredMethodNames,
            Map<String, String> fieldTypes,
            Map<String, String> localVarTypes,
            Set<String> calls
    ) {
        // Do not descend into local class/interface/enum/record declarations.
        if (node instanceof TypeDeclaration<?>) {
            return;
        }

        if (node instanceof VariableDeclarator declarator) {
            String resolved = resolveAstType(declarator.getType(), packageName, imports, typeParams);
            if (resolved == null && declarator.getInitializer().isPresent()) {
                resolved = tryResolveExpressionType(declarator.getInitializer().get());
            }
            if (resolved != null) {
                localVarTypes.put(declarator.getNameAsString(), resolved);
            }
        } else if (node instanceof MethodCallExpr call) {
            String formatted = resolveMethodCall(
                    call,
                    currentTypeQualifiedName,
                    packageName,
                    imports,
                    staticImports,
                    typeParams,
                    extendedTypes,
                    declaredMethodNames,
                    fieldTypes,
                    localVarTypes
            );
            if (formatted != null) {
                calls.add(formatted);
            }
        } else if (node instanceof ObjectCreationExpr creation) {
            String formatted = resolveObjectCreation(creation, packageName, imports, typeParams);
            if (formatted != null) {
                calls.add(formatted);
            }
            // Visit constructor arguments, but skip anonymous class body declarations.
            creation.getScope().ifPresent(scope ->
                    walkBody(scope, currentTypeQualifiedName, currentTypeSimpleName, packageName, imports, staticImports, typeParams, extendedTypes, declaredMethodNames, fieldTypes, localVarTypes, calls)
            );
            for (Expression arg : creation.getArguments()) {
                walkBody(arg, currentTypeQualifiedName, currentTypeSimpleName, packageName, imports, staticImports, typeParams, extendedTypes, declaredMethodNames, fieldTypes, localVarTypes, calls);
            }
            return;
        } else if (node instanceof ExplicitConstructorInvocationStmt invocation) {
            int argCount = invocation.getArguments().size();
            if (invocation.isThis()) {
                calls.add(currentTypeQualifiedName + "#" + currentTypeSimpleName + "#" + argCount);
            } else {
                for (String superType : extendedTypes) {
                    calls.add(superType + "#" + simpleName(superType) + "#" + argCount);
                }
            }
        } else if (node instanceof MethodReferenceExpr ref) {
            String formatted = resolveMethodReference(
                    ref,
                    currentTypeQualifiedName,
                    packageName,
                    imports,
                    typeParams,
                    fieldTypes,
                    localVarTypes
            );
            if (formatted != null) {
                calls.add(formatted);
            }
        }

        for (Node child : node.getChildNodes()) {
            walkBody(
                    child,
                    currentTypeQualifiedName,
                    currentTypeSimpleName,
                    packageName,
                    imports,
                    staticImports,
                    typeParams,
                    extendedTypes,
                    declaredMethodNames,
                    fieldTypes,
                    localVarTypes,
                    calls
            );
        }
    }

    private String resolveMethodCall(
            MethodCallExpr call,
            String currentTypeQualifiedName,
            String packageName,
            List<String> imports,
            Map<String, String> staticImports,
            Set<String> typeParams,
            List<String> extendedTypes,
            Set<String> declaredMethodNames,
            Map<String, String> fieldTypes,
            Map<String, String> localVarTypes
    ) {
        String methodName = call.getNameAsString();
        int argCount = call.getArguments().size();

        // 1. Prefer SymbolSolver resolution for full cross-file & chained-call accuracy.
        try {
            ResolvedMethodDeclaration resolved = call.resolve();
            String declaringType = resolved.declaringType().getQualifiedName();
            return formatResolvedCall(declaringType, resolved.getName(), resolved);
        } catch (Exception ignored) {
            // Fall back to AST heuristics below.
        }

        // 2. Bare call: foo(...)
        if (call.getScope().isEmpty()) {
            if (declaredMethodNames.contains(methodName)) {
                return currentTypeQualifiedName + "#" + methodName + "#" + argCount;
            }
            String staticTarget = staticImports.get(methodName);
            if (staticTarget != null) {
                return staticTarget + "#" + methodName + "#" + argCount;
            }
            return currentTypeQualifiedName + "#" + methodName + "#" + argCount;
        }

        Expression scope = call.getScope().get();

        // 3. this.foo(...)
        if (scope instanceof ThisExpr) {
            return currentTypeQualifiedName + "#" + methodName + "#" + argCount;
        }

        // 4. super.foo(...)
        if (scope instanceof SuperExpr) {
            if (!extendedTypes.isEmpty()) {
                return extendedTypes.getFirst() + "#" + methodName + "#" + argCount;
            }
            return null;
        }

        // 5. var.foo(...) or ClassName.foo(...)
        if (scope instanceof NameExpr nameExpr) {
            String scopeName = nameExpr.getNameAsString();
            String targetType = localVarTypes.get(scopeName);
            if (targetType == null) {
                targetType = resolveTypeName(scopeName, packageName, imports, typeParams);
            }
            return targetType == null ? null : targetType + "#" + methodName + "#" + argCount;
        }

        // 6. this.field.foo(...)
        if (scope instanceof FieldAccessExpr fieldAccess && fieldAccess.getScope() instanceof ThisExpr) {
            String targetType = fieldTypes.get(fieldAccess.getNameAsString());
            if (targetType != null) {
                return targetType + "#" + methodName + "#" + argCount;
            }
        }

        // 7. Arbitrary chained call fallback: try resolving only the scope expression type.
        String scopeType = tryResolveExpressionType(scope);
        if (scopeType != null) {
            return scopeType + "#" + methodName + "#" + argCount;
        }

        return null;
    }

    private String resolveObjectCreation(
            ObjectCreationExpr creation,
            String packageName,
            List<String> imports,
            Set<String> typeParams
    ) {
        int argCount = creation.getArguments().size();
        try {
            ResolvedConstructorDeclaration resolved = creation.resolve();
            String declaringType = resolved.declaringType().getQualifiedName();
            return formatResolvedCall(declaringType, simpleName(declaringType), resolved);
        } catch (Exception ignored) {
            String targetType = resolveClassOrInterfaceType(creation.getType(), packageName, imports, typeParams);
            return targetType == null ? null : targetType + "#" + simpleName(targetType) + "#" + argCount;
        }
    }

    private String resolveMethodReference(
            MethodReferenceExpr ref,
            String currentTypeQualifiedName,
            String packageName,
            List<String> imports,
            Set<String> typeParams,
            Map<String, String> fieldTypes,
            Map<String, String> localVarTypes
    ) {
        String identifier = ref.getIdentifier();
        try {
            ResolvedMethodDeclaration resolved = ref.resolve();
            return resolved.declaringType().getQualifiedName() + "#" + resolved.getName();
        } catch (Exception ignored) {
            // Fall back to scope heuristic.
        }

        Expression scope = ref.getScope();
        if (scope instanceof ThisExpr) {
            return currentTypeQualifiedName + "#" + identifier;
        }
        if (scope instanceof TypeExpr typeExpr) {
            String targetType = resolveAstType(typeExpr.getType(), packageName, imports, typeParams);
            if (targetType != null) {
                String methodName = "new".equals(identifier) ? simpleName(targetType) : identifier;
                return targetType + "#" + methodName;
            }
        }
        if (scope instanceof NameExpr nameExpr) {
            String scopeName = nameExpr.getNameAsString();
            String targetType = localVarTypes.getOrDefault(
                    scopeName,
                    resolveTypeName(scopeName, packageName, imports, typeParams)
            );
            if (targetType != null) {
                return targetType + "#" + identifier;
            }
        }
        if (scope instanceof FieldAccessExpr fieldAccess && fieldAccess.getScope() instanceof ThisExpr) {
            String targetType = fieldTypes.get(fieldAccess.getNameAsString());
            if (targetType != null) {
                return targetType + "#" + identifier;
            }
        }
        return null;
    }

    private String formatResolvedCall(String declaringType, String name, ResolvedMethodLikeDeclaration resolved) {
        int paramCount = resolved.getNumberOfParams();
        List<String> paramSimpleTypes = new ArrayList<>(paramCount);
        for (int i = 0; i < paramCount; i++) {
            try {
                paramSimpleTypes.add(erasedSimpleName(resolved.getParam(i).describeType()));
            } catch (Exception ignored) {
                paramSimpleTypes.add("");
            }
        }
        String paramList = String.join(",", paramSimpleTypes);
        return declaringType + "#" + name + "#" + paramCount + "#" + paramList;
    }

    private String tryResolveExpressionType(Expression expression) {
        try {
            ResolvedType type = expression.calculateResolvedType();
            if (type.isReferenceType()) {
                return type.asReferenceType().getQualifiedName();
            }
        } catch (Exception ignored) {
            // Unresolved expression type.
        }
        return null;
    }

    private String erasedSimpleName(String typeDescription) {
        String s = typeDescription == null ? "" : typeDescription.trim();
        int angle = s.indexOf('<');
        if (angle >= 0) {
            s = s.substring(0, angle).trim();
        }
        boolean isVarArgs = s.endsWith("...");
        if (isVarArgs) {
            s = s.substring(0, s.length() - 3).trim();
        }
        String arraySuffix = "";
        while (s.endsWith("[]")) {
            arraySuffix += "[]";
            s = s.substring(0, s.length() - 2).trim();
        }
        int lastDot = s.lastIndexOf('.');
        String simple = lastDot >= 0 ? s.substring(lastDot + 1) : s;
        return simple + arraySuffix + (isVarArgs ? "..." : "");
    }

    private String simpleName(String qualifiedName) {
        int lastDot = qualifiedName.lastIndexOf('.');
        return lastDot >= 0 ? qualifiedName.substring(lastDot + 1) : qualifiedName;
    }

    private String typeKind(TypeDeclaration<?> type) {
        if (type instanceof ClassOrInterfaceDeclaration declaration) {
            return declaration.isInterface() ? "INTERFACE" : "CLASS";
        }
        if (type instanceof EnumDeclaration) {
            return "ENUM";
        }
        if (type instanceof RecordDeclaration) {
            return "RECORD";
        }
        if (type instanceof AnnotationDeclaration) {
            return "ANNOTATION";
        }
        return "TYPE";
    }

    private int lineOf(Node node) {
        return node.getBegin().map(position -> position.line).orElse(-1);
    }

    private int endLineOf(Node node) {
        return node.getEnd().map(position -> position.line).orElse(-1);
    }

    private List<ParsedParameter> extractParameters(NodeList<Parameter> parameters) {
        return parameters.stream()
                .map(parameter -> new ParsedParameter(
                        parameter.getNameAsString(),
                        parameter.getTypeAsString(),
                        parameter.isVarArgs()
                ))
                .toList();
    }

    private String parameterTypeSignature(List<ParsedParameter> parameters) {
        return parameters.stream()
                .map(parameter -> parameter.type() + (parameter.varArgs() ? "..." : ""))
                .collect(Collectors.joining(", "));
    }
}
