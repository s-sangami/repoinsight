package com.repoinsight.backend;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.stereotype.Component;

/**
 * Creates the index tables at startup. ddl-auto=update cannot make a vector column or an HNSW index,
 * so the SQL lives in index-status.sql and index-chunks.sql and is idempotent.
 *
 * <p>The status table needs nothing special and always runs. The chunk table needs the pgvector
 * extension: if it is missing (a plain postgres image), the app still starts and indexing reports
 * itself unavailable instead of breaking everything else.
 */
@Component
public class IndexSchemaInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(IndexSchemaInitializer.class);

    private final DataSource dataSource;
    private final JdbcTemplate jdbc;
    private final IndexingProperties props;
    private volatile boolean chunkTableReady;

    public IndexSchemaInitializer(DataSource dataSource, JdbcTemplate jdbc, IndexingProperties props) {
        this.dataSource = dataSource;
        this.jdbc = jdbc;
        this.props = props;
    }

    /** True once code_chunks exists, i.e. the pgvector extension was available. */
    public boolean chunkTableReady() {
        return chunkTableReady;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!props.enabled()) {
            log.info("RAG indexing is disabled (app.index.enabled=false); index tables not created");
            return;
        }
        try {
            apply("index-status.sql");
            int stale = jdbc.update("""
                    UPDATE repo_index_status SET status = 'failed', updated_at = now(),
                           error_message = 'Indexing was interrupted.'
                    WHERE status = 'pending' AND updated_at < now() - make_interval(secs => ?)""",
                    props.stalePendingAfter().toSeconds());
            if (stale > 0) {
                log.warn("Marked {} stale pending index rows as failed", stale);
            }
        } catch (RuntimeException e) {
            log.error("Could not create the index status table; indexing is unavailable", e);
            return;
        }
        try {
            apply("index-chunks.sql");
            chunkTableReady = true;
        } catch (RuntimeException e) {
            log.error("Could not create code_chunks (is the pgvector extension installed? the docker image "
                    + "must be pgvector/pgvector:pg16); indexing is unavailable: {}", e.getMessage());
        }
    }

    private void apply(String resource) {
        ResourceDatabasePopulator populator = new ResourceDatabasePopulator(new ClassPathResource(resource));
        populator.setSqlScriptEncoding("UTF-8");
        populator.execute(dataSource);
    }
}
