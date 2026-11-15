-- docs/chat-api.md section 6, as specified. Only change: IF NOT EXISTS so it can run on every startup.
CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE IF NOT EXISTS code_chunks (
  id          bigserial    PRIMARY KEY,
  repo        text         NOT NULL,   -- owner/name, lower case, e.g. 'pytest-dev/pytest'
  commit_sha  text         NOT NULL,   -- HEAD commit SHA the chunks were cut from
  file        text         NOT NULL,   -- repo-relative path, forward slashes
  chunk_id    integer      NOT NULL,   -- 0-based position within the file
  start_line  integer      NOT NULL,   -- 1-based, inclusive
  end_line    integer      NOT NULL,   -- 1-based, inclusive
  text        text         NOT NULL,   -- exact source slice; a file's chunks in chunk_id order rebuild it
  risk_score  real,                    -- file's score, null if the file is not scored
  risk_level  text,                    -- 'HIGH' | 'MEDIUM' | 'LOW', null if not scored
  top_owner   text,                    -- name of the largest owner ('Others' skipped), null if not scored
  co_changed  jsonb        NOT NULL DEFAULT '[]',  -- up to 10 partner paths
  embedding   vector(384)  NOT NULL,   -- all-MiniLM-L6-v2, L2-normalised
  UNIQUE (repo, commit_sha, file, chunk_id),
  CHECK (start_line >= 1 AND end_line >= start_line)
);

CREATE INDEX IF NOT EXISTS code_chunks_repo_sha ON code_chunks (repo, commit_sha);
CREATE INDEX IF NOT EXISTS code_chunks_embedding ON code_chunks USING hnsw (embedding vector_cosine_ops);
