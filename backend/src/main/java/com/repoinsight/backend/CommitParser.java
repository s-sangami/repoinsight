package com.repoinsight.backend;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.treewalk.CanonicalTreeParser;
import org.eclipse.jgit.util.io.DisabledOutputStream;
import org.springframework.stereotype.Service;

@Service
public class CommitParser {

    public List<CommitInfo> parse(File repoDir) throws Exception {
        List<CommitInfo> result = new ArrayList<>();

        try (Git git = Git.open(repoDir);
             Repository repo = git.getRepository();
             DiffFormatter df = new DiffFormatter(DisabledOutputStream.INSTANCE)) {

            df.setRepository(repo);
            df.setDetectRenames(true);

            for (RevCommit commit : git.log().call()) {
                List<String> files = new ArrayList<>();

                // Merge commits (2+ parents) are skipped for file diffs
                if (commit.getParentCount() <= 1) {
                    List<DiffEntry> diffs;
                    if (commit.getParentCount() == 0) {
                        // first commit: compare against an empty tree
                        diffs = df.scan(
                                new org.eclipse.jgit.treewalk.EmptyTreeIterator(),
                                treeOf(repo, commit));
                    } else {
                        diffs = df.scan(
                                treeOf(repo, commit.getParent(0)),
                                treeOf(repo, commit));
                    }
                    for (DiffEntry d : diffs) {
                        files.add(d.getChangeType() == DiffEntry.ChangeType.DELETE
                                ? d.getOldPath() : d.getNewPath());
                    }
                }

                result.add(new CommitInfo(
                        commit.getName(),
                        commit.getAuthorIdent().getName(),
                        commit.getAuthorIdent().getEmailAddress(),
                        commit.getAuthorIdent().getWhenAsInstant(),
                        commit.getShortMessage(),
                        files));
            }
        }
        return result;
    }

    private CanonicalTreeParser treeOf(Repository repo, RevCommit commit) throws Exception {
        try (ObjectReader reader = repo.newObjectReader()) {
            CanonicalTreeParser parser = new CanonicalTreeParser();
            parser.reset(reader, commit.getTree().getId());
            return parser;
        }
    }
}