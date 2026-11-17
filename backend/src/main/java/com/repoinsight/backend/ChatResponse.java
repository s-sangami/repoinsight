package com.repoinsight.backend;

import java.util.List;

public record ChatResponse(String answer, List<String> sources) {}
