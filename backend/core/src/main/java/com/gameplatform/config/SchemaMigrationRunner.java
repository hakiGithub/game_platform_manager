package com.gameplatform.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StreamUtils;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;

/**
 * 数据库Schema迁移执行器
 * 启动时自动执行幂等的ALTER TABLE语句，确保新增列存在
 *
 * <p>实现 {@link InitializingBean}（而非 ApplicationRunner）：
 * 在 Bean 初始化阶段完成迁移，早于 @Scheduled 定时任务的首次执行，
 * 避免「定时任务先于迁移运行」的启动竞态（如 HostMonitorTask 查询未迁移的新列）。</p>
 *
 * <p>ADR-0015：迁移体系仅对 SQLite 生效——db/migration/ 下的脚本为 SQLite 方言，
 * 且 MySQL/PostgreSQL 的全新库由 DatabaseInitializer 按 schema-{方言}.sql
 * 一次性建立最新完整结构（含任务中心/定时计划表），无需重放迁移。</p>
 *
 * @author GamePlatform
 * @version 1.1.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SchemaMigrationRunner implements InitializingBean {

    private final DatabaseDialectResolver dialectResolver;
    private final JdbcTemplate jdbcTemplate;

    @Override
    public void afterPropertiesSet() {
        if (dialectResolver.resolve() != DatabaseDialect.SQLITE) {
            log.info("Schema迁移: 当前方言非 SQLite，跳过 SQLite 专属迁移体系");
            return;
        }
        ensureColumnExists("game_instance", "runtime_metadata", "TEXT");
        // V1.5: 任务中心模块建表（task_record + task_log）
        ensureSqlFileExecuted("task_record", "db/migration/V1.5__task_center.sql");
        // V1.6: 主机局域网标识 is_lan_host（ADR-0004，见 db/migration/V1.6__add_host_lan_flag.sql）
        ensureColumnExists("host_info", "is_lan_host", "BOOLEAN DEFAULT 0");
        // V1.7: 定时计划模块建表（scheduled_task + scheduled_task_run + scheduled_task_run_log，ADR-0011）
        ensureSqlFileExecuted("scheduled_task", "db/migration/V1.7__scheduled_task.sql");
        // V1.8: RCON 标准键归一化（ADR-0016 决策 4，数据迁移；UPDATE 的 WHERE 条件使其幂等可重放）
        runDataMigration("db/migration/V1.8__normalize_rcon_config_keys.sql");
        // V1.9: 系统设置持久化表（backlog #03；存量 SQLite 库启动时自动补表）
        ensureSqlFileExecuted("sys_setting", "db/migration/V1.9__sys_setting.sql");
        // V1.11: API 令牌表（ADR-0029 长期可吊销凭证）
        ensureSqlFileExecuted("api_token", "db/migration/V1.11__api_token.sql");
        // V1.12: 平台插件商店（ADR-0038）
        ensureSqlFileExecuted("plugin_store_source", "db/migration/V1.12__plugin_store.sql");
        // V1.13: 平台插件包静态准入校验与缓存（ADR-0039）
        ensureSqlFileExecuted("plugin_store_inspection", "db/migration/V1.13__plugin_store_validation.sql");
    }

    /**
     * 执行数据迁移 SQL（无标志性表可查，靠语句自身的幂等 WHERE 条件保证可重放）。
     */
    private void runDataMigration(String sqlFile) {
        try {
            log.info("Schema迁移: 执行数据迁移 {}", sqlFile);
            ClassPathResource resource = new ClassPathResource(sqlFile);
            String sql = StreamUtils.copyToString(resource.getInputStream(), StandardCharsets.UTF_8);
            String stripped = sql.lines()
                    .filter(line -> !line.trim().startsWith("--"))
                    .reduce((a, b) -> a + "\n" + b)
                    .orElse("");
            String[] statements = stripped.split(";");
            for (String statement : statements) {
                String trimmed = statement.trim();
                if (!trimmed.isEmpty()) {
                    jdbcTemplate.execute(trimmed);
                }
            }
            log.info("Schema迁移: 数据迁移 {} 执行完成", sqlFile);
        } catch (Exception e) {
            log.error("Schema迁移: 执行数据迁移 {} 失败: {}", sqlFile, e.getMessage());
        }
    }

    /**
     * 确保指定 SQL 文件已执行（通过检查标志性表是否存在判断）
     *
     * <p>用于执行 migration 目录下的建表 SQL。SQL 文件应使用 CREATE TABLE IF NOT EXISTS
     * 确保幂等。SQLite 不支持一次执行多条语句，需逐条执行。
     *
     * @param markerTable 标志性表名（用于判断是否已执行）
     * @param sqlFile     classpath 下的 SQL 文件路径
     */
    private void ensureSqlFileExecuted(String markerTable, String sqlFile) {
        try {
            if (isTableExists(markerTable)) {
                log.debug("Schema迁移: 表 {} 已存在，跳过 {}", markerTable, sqlFile);
                return;
            }
            log.info("Schema迁移: 表 {} 不存在，执行 SQL 文件 {}", markerTable, sqlFile);
            ClassPathResource resource = new ClassPathResource(sqlFile);
            String sql = StreamUtils.copyToString(resource.getInputStream(), StandardCharsets.UTF_8);
            // SQLite 不支持一次执行多条语句，按分号拆分逐条执行
            // 先剔除整行注释，避免建表语句因前置于注释块之后被整段跳过
            String stripped = sql.lines()
                    .filter(line -> !line.trim().startsWith("--"))
                    .reduce((a, b) -> a + "\n" + b)
                    .orElse("");
            String[] statements = stripped.split(";");
            for (String statement : statements) {
                String trimmed = statement.trim();
                if (!trimmed.isEmpty()) {
                    jdbcTemplate.execute(trimmed);
                }
            }
            log.info("Schema迁移: SQL 文件 {} 执行完成", sqlFile);
        } catch (Exception e) {
            log.error("Schema迁移: 执行 SQL 文件 {} 失败: {}", sqlFile, e.getMessage());
        }
    }

    /**
     * 检查表是否存在
     */
    private boolean isTableExists(String tableName) {
        try {
            String sql = "SELECT name FROM sqlite_master WHERE type='table' AND name=?";
            String result = jdbcTemplate.queryForObject(sql, String.class, tableName);
            return result != null;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 确保指定表的列存在，不存在则添加
     *
     * @param tableName  表名
     * @param columnName 列名
     * @param columnType 列类型（如 TEXT）
     */
    private void ensureColumnExists(String tableName, String columnName, String columnType) {
        try {
            // 表尚不存在时（全新数据库，表将由 DatabaseInitializer 按最新 schema.sql 创建）直接跳过
            if (!isTableExists(tableName)) {
                log.debug("Schema迁移: 表 {} 尚不存在，跳过列迁移 {}.{}", tableName, tableName, columnName);
                return;
            }
            List<String> columns = new ArrayList<>();
            jdbcTemplate.query("PRAGMA table_info(" + tableName + ")", (ResultSet rs) -> {
                columns.add(rs.getString("name"));
            });

            if (!columns.contains(columnName)) {
                String sql = String.format("ALTER TABLE %s ADD COLUMN %s %s",
                        tableName, columnName, columnType);
                jdbcTemplate.execute(sql);
                log.info("Schema迁移: 已添加列 {}.{} {}", tableName, columnName, columnType);
            } else {
                log.debug("Schema迁移: 列 {}.{} 已存在，跳过", tableName, columnName);
            }
        } catch (Exception e) {
            log.error("Schema迁移失败: {}.{} - {}", tableName, columnName, e.getMessage());
        }
    }
}
