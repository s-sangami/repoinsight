package com.repoinsight.backend;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class FileController {

    private final FileQueryService fileQueryService;

    public FileController(FileQueryService fileQueryService) {
        this.fileQueryService = fileQueryService;
    }

    @GetMapping("/files")
    public Map<String, Object> files(
            @RequestParam String repo,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return fileQueryService.getFiles(repo, page, size);
    }
}