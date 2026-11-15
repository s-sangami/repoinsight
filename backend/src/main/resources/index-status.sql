-- Per-commit state of the RAG index. No pgvector needed, so this one always runs.
CREATE TABLE IF NOT EXISTS repo_index_status (
  repo            text        NOT NULL,   -- owner/name, lower case
  commit_sha      text        NOT NULL,
  status          text        NOT NULL CHECK (status IN ('pending','ready','failed')),
  file_count      integer,
  chunk_count     integer,
  embedding_model text        NOT NULL DEFAULT 'all-MiniLM-L6-v2',
  error_message   text,                   -- generic text; never provider detail
  overview        text,                   -- the cached onboarding paragraph, null until generated
  overview_model  text,
  requested_at    timestamptz NOT NULL,
  updated_at      timestamptz NOT NULL,
  PRIMARY KEY (repo, commit_sha)
);
