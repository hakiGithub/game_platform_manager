package com.gameplatform.plugin.store;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.util.StreamUtils;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertTrue;

class DatabaseSchemaContractTest {

    @Test
    void allDialectsAndSqliteMigrationsDeclarePluginPackageValidationSchema() throws Exception {
        for (String file : new String[]{"db/schema-sqlite.sql", "db/schema-mysql.sql", "db/schema-postgresql.sql"}) {
            String sql = read(file);
            assertTrue(sql.contains("CREATE TABLE IF NOT EXISTS plugin_store_source"), file);
            assertTrue(sql.contains("CREATE TABLE IF NOT EXISTS plugin_store_asset"), file);
            assertTrue(sql.contains("CREATE TABLE IF NOT EXISTS plugin_store_installed"), file);
            assertTrue(sql.contains("CREATE TABLE IF NOT EXISTS plugin_store_inspection"), file);
            assertTrue(sql.contains("validation_status"), file);
            assertTrue(sql.contains("filtered_summary"), file);
            assertTrue(sql.contains("plugin_version"), file);
            assertTrue(sql.contains("has_ui"), file);
            assertTrue(sql.contains("validator_version"), file);
        }
        String v13 = read("db/migration/V1.13__plugin_store_validation.sql");
        assertTrue(v13.contains("ALTER TABLE plugin_store_source ADD COLUMN validation_status"));
        assertTrue(v13.contains("ALTER TABLE plugin_store_asset ADD COLUMN sha256"));
        assertTrue(v13.contains("CREATE TABLE IF NOT EXISTS plugin_store_inspection"));
    }

    private static String read(String file) throws Exception {
        return StreamUtils.copyToString(new ClassPathResource(file).getInputStream(), StandardCharsets.UTF_8);
    }
}
