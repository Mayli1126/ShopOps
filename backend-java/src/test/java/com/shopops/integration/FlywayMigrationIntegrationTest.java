package com.shopops.integration;

import com.shopops.support.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FlywayMigrationIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void emptyDatabaseMigratesToExactly53BusinessTables() {
        Integer tableCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM information_schema.tables "
                        + "WHERE table_schema = DATABASE() AND table_name <> 'flyway_schema_history'",
                Integer.class);
        assertEquals(53, tableCount);

        Integer historyCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history WHERE version = '1' AND success = 1",
                Integer.class);
        assertEquals(1, historyCount);

        Integer versionColumn = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM information_schema.columns "
                        + "WHERE table_schema = DATABASE() AND table_name = 'approval_requests' AND column_name = 'version'",
                Integer.class);
        assertEquals(1, versionColumn);

        List<String> agentTables = jdbcTemplate.queryForList(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE() "
                        + "AND table_name IN ('agent_runs','agent_checkpoints','agent_tool_calls','knowledge_documents','eval_cases','eval_results')",
                String.class);
        assertTrue(agentTables.isEmpty(), "shopops database must not contain shopops_agent tables");
    }
}
