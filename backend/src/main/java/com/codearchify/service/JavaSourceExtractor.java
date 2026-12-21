package com.codearchify.service;

import com.codearchify.dto.ParsedMethod;
import com.codearchify.dto.ParsedType;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.*;
import org.springframework.stereotype.Component;
import com.codearchify.dto.ParsedParameter;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.ThisExpr;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import com.github.javaparser.ast.NodeList;

@Component
public class JavaSourceExtractor {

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
                .filter(importDecl -> !importDecl.isStatic())
                .map(importDecl -> importDecl.getNameAsString()
                        + (importDecl.isAsterisk() ? ".*" : ""))
                .distinct()
                .toList();

        for (TypeDeclaration<?> type : unit.getTypes()) {
            collectType(type, packageName, "", filePath, imports, result,packageImports);
        }

        return result;
    }

    private void collectType(
            TypeDeclaration<?> type,
            String packageName,
            String parentQualifiedName,
            String filePath,
            List<String> imports,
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

        List<ParsedMethod> methods = new ArrayList<>();
        List<String> injectedTypes = new ArrayList<>();
        Map<String, String> variableTypes = new HashMap<>();

        for (BodyDeclaration<?> member : type.getMembers()) {
            if (member instanceof FieldDeclaration field) {
                String rawType = stripGenerics(field.getElementType().asString());
                String resolved = resolveTypeName(rawType, packageName, imports);
                injectedTypes.add(resolved);
                field.getVariables().forEach(v -> variableTypes.put(v.getNameAsString(), resolved));
            } else if (member instanceof ConstructorDeclaration constructor) {
                for (ParsedParameter param : extractParameters(constructor.getParameters())) {
                    String rawType = stripGenerics(param.type());
                    String resolved = resolveTypeName(rawType, packageName, imports);
                    injectedTypes.add(resolved);
                    variableTypes.put(param.name(), resolved);
                }
            }
        }

        for (BodyDeclaration<?> member : type.getMembers()) {
            if (member instanceof FieldDeclaration) {
                continue;
            } else if (member instanceof MethodDeclaration method) {
                List<ParsedParameter> parameters = extractParameters(method.getParameters());

                methods.add(new ParsedMethod(
                        method.getNameAsString(),
                        "METHOD",
                        method.getNameAsString() + "(" + parameterTypeSignature(parameters) + ")",
                        method.getTypeAsString(),
                        parameters,
                        lineOf(method),
                        endLineOf(method),
                        extractCalls(method, qualifiedName, packageName, imports, variableTypes)
                ));
            } else if (member instanceof ConstructorDeclaration constructor) {
                List<ParsedParameter> parameters = extractParameters(constructor.getParameters());

                methods.add(new ParsedMethod(
                        constructor.getNameAsString(),
                        "CONSTRUCTOR",
                        constructor.getNameAsString() + "(" + parameterTypeSignature(parameters) + ")",
                        "",
                        parameters,
                        lineOf(constructor),
                        endLineOf(constructor),
                        extractCalls(constructor, qualifiedName, packageName, imports, variableTypes)
                ));
            }
        }

        List<String> extendedTypes = new ArrayList<>();
        List<String> implementedTypes = new ArrayList<>();

        if (type instanceof ClassOrInterfaceDeclaration declaration) {
            extendedTypes = resolveTypeNames(
                    declaration.getExtendedTypes(),
                    packageName,
                    imports
            );
            implementedTypes = resolveTypeNames(
                    declaration.getImplementedTypes(),
                    packageName,
                    imports
            );
        } else if (type instanceof EnumDeclaration declaration) {
            implementedTypes = resolveTypeNames(
                    declaration.getImplementedTypes(),
                    packageName,
                    imports
            );
        } else if (type instanceof RecordDeclaration declaration) {
            implementedTypes = resolveTypeNames(
                    declaration.getImplementedTypes(),
                    packageName,
                    imports
            );
        }

        result.add(new ParsedType(
                packageName,
                qualifiedName,
                name,
                typeKind(type),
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
                collectType(nestedType, packageName, qualifiedName, filePath, imports, result, packageImports);
            }
        }
    }


    private List<String> resolveTypeNames(
            NodeList<ClassOrInterfaceType> types,
            String packageName,
            List<String> imports
    ) {
        return types.stream()
                .map(ClassOrInterfaceType::getNameWithScope)
                .map(name -> resolveTypeName(name, packageName, imports))
                .distinct()
                .toList();
    }

    private String resolveTypeName(
            String name,
            String packageName,
            List<String> imports
    ) {
        for (String importedType : imports) {
            String importedSimpleName =
                    importedType.substring(importedType.lastIndexOf('.') + 1);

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

        return packageName.isBlank()
                ? name
                : packageName + "." + name;
    }

    private List<String> extractCalls(
            Node bodyNode,
            String currentTypeQualifiedName,
            String packageName,
            List<String> imports,
            Map<String, String> variableTypes
    ) {
        return bodyNode.findAll(MethodCallExpr.class).stream()
                .map(call -> {
                    String methodName = call.getNameAsString();
                    if (call.getScope().isEmpty() || call.getScope().get() instanceof ThisExpr) {
                        return currentTypeQualifiedName + "#" + methodName;
                    }
                    if (call.getScope().get() instanceof NameExpr nameExpr) {
                        String scopeName = nameExpr.getNameAsString();
                        String targetType = variableTypes.getOrDefault(
                                scopeName,
                                resolveTypeName(scopeName, packageName, imports)
                        );
                        return targetType + "#" + methodName;
                    }
                    return null;
                })
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
    }

    private String stripGenerics(String typeName) {
        int angleBracket = typeName.indexOf('<');
        return angleBracket >= 0 ? typeName.substring(0, angleBracket).trim() : typeName.trim();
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