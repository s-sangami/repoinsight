package com.repoinsight.backend;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.jgit.api.Git;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class IngestService {

    private static final Path BASE_DIR = Path.of("repos");

    private final CommitParser commitParser;
    private final CommitRepository commitRepository;

    public IngestService(CommitParser commitParser, CommitRepository commitRepository) {
        this.commitParser = commitParser;
        this.commitRepository = commitRepository;
    }

    @Transactional
    public Map<String, Object> ingest(String repoUrl) throws Exception {
        String repoName = extractRepoName(repoUrl);
        Path target = BASE_DIR.resolve(repoName);

        if (!Files.exists(target)) {
            Files.createDirectories(BASE_DIR);
            Git.cloneRepository()
                    .setURI(repoUrl)
                    .setDirectory(target.toFile())
                    .call()
                    .close();
        }

        boolean alreadyIngested = commitRepository.existsByRepo(repoName);

        if (!alreadyIngested) {
            List<CommitEntity> entities = new ArrayList<>();
            for (CommitInfo c : commitParser.parse(target.toFile())) {
                CommitEntity e = new CommitEntity();
                e.setRepo(repoName);
                e.setHash(c.hash());
                e.setAuthor(c.author());
                e.setEmail(c.email());
                e.setCommittedAt(c.timestamp());
                String msg = c.message();
                e.setMessage(msg != null && msg.length() > 2000 ? msg.substring(0, 2000) : msg);

                for (String path : c.files()) {
                    CommitFile cf = new CommitFile();
                    cf.setCommit(e);
                    cf.setFilePath(path);
                    e.getFiles().add(cf);
                }
                entities.add(e);
            }
            commitRepository.saveAll(entities);
        }

        return Map.of(
                "repo", repoName,
                "path", target.toString(),
                "commitCount", commitRepository.countByRepo(repoName),
                "alreadyIngested", alreadyIngested
        );
    }

    // "https://github.com/owner/name.git" -> "owner-name"
    private String extractRepoName(String url) {
        String cleaned = url.replaceAll("/+$", "").replaceAll("\\.git$", "");
        String[] parts = cleaned.split("/");
        return parts[parts.length - 2] + "-" + parts[parts.length - 1];
    }
}