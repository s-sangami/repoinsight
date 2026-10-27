package com.repoinsight.backend;

public class AnalysisException extends RuntimeException {

    private final ErrorCode code;

    public AnalysisException(ErrorCode code, String message) {
        super(message);
        this.code = code;
    }

    public ErrorCode code() { return code; }
}
