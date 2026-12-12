package com.apptracker.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

class RowLevelSecurityTest extends IntegrationTestBase {

    @Autowired JdbcTemplate jdbc;

    @Test
    void everyPublicTableHasRowLevelSecurityEnabled() {
        List<String> unprotected = jdbc.queryForList(
                "SELECT c.relname FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace "
                        + "WHERE n.nspname = 'public' AND c.relkind = 'r' AND NOT c.relrowsecurity",
                String.class);
        assertThat(unprotected).isEmpty();
    }
}
