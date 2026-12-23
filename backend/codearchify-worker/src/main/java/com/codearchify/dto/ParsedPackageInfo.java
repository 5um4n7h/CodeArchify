package com.codearchify.dto;

import java.util.List;

public record ParsedPackageInfo(String packageName, List<ParsedAnnotation> annotations) {
}
