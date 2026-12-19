package com.gameplatform.plugin.store;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.util.StreamUtils;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertTrue;

class DatabaseSchemaContractTest {

    @Test
    void allDialectsAndSqliteMigrationDeclarePluginStoreTables() throws Exception {
        for (String file : new String[]{
                "db/schema-sqlite.sql", "db/schema-mysql.sql", "db/schema-postgresql.sql",
                "db/migration/V1.12__plugin_store.sql"}) {
            String sql = StreamUtils.copyToString(new ClassPathResource(file).getInputStream(), StandardCharsets.UTF_8);
            assertTrue(sql.contains("CREATE TABLE IF NOT EXISTS plugin_store_source"), file);
            assertTrue(sql.contains("CREATE TABLE IF NOT EXISTS plugin_store_asset"), file);
            assertTrue(sql.contains("CREATE TABLE IF NOT EXISTS plugin_store_installed"), file);
            assertTrue(sql.contains("token_encrypted"), file);
            assertTrue(sql.contains("sha256"), file);
        }
    }
}
