package com.codearchify.service;

import com.codearchify.dto.ParsedMethod;
import com.codearchify.dto.ParsedType;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.*;
import org.springframework.stereotype.Component;
import com.codearchify.dto.ParsedParameter;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import com.github.javaparser.ast.NodeList;

@Component
public class JavaSourceExtractor {

    public List<ParsedType> extract(CompilationUnit unit, String filePath) {
        String packageName = unit.getPackageDeclaration()
                .map(declaration -> declaration.getNameAsString())
                .orElse("");

        List<ParsedType> result = new ArrayList<>();

        for (TypeDeclaration<?> type : unit.getTypes()) {
            collectType(type, packageName, "", filePath, result);
        }

        return result;
    }

    private void collectType(
            TypeDeclaration<?> type,
            String packageName,
            String parentQualifiedName,
            String filePath,
            List<ParsedType> result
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

        for (BodyDeclaration<?> member : type.getMembers()) {
            if (member instanceof MethodDeclaration method) {
                List<ParsedParameter> parameters = extractParameters(method.getParameters());

                methods.add(new ParsedMethod(
                        method.getNameAsString(),
                        "METHOD",
                        method.getNameAsString() + "(" + parameterTypeSignature(parameters) + ")",
                        method.getTypeAsString(),
                        parameters,
                        lineOf(method),
                        endLineOf(method)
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
                        endLineOf(constructor)
                ));
            }
        }

        result.add(new ParsedType(
                packageName,
                qualifiedName,
                name,
                typeKind(type),
                filePath.replace('\\', '/'),
                lineOf(type),
                endLineOf(type),
                List.copyOf(methods)
        ));

        // Include nested class/interface/enum/record declarations.
        for (BodyDeclaration<?> member : type.getMembers()) {
            if (member instanceof TypeDeclaration<?> nestedType) {
                collectType(nestedType, packageName, qualifiedName, filePath, result);
            }
        }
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