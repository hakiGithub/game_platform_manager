-- V1.13: 平台插件商店准入校验、有效目录元数据与校验缓存（ADR-0039）
ALTER TABLE plugin_store_source ADD COLUMN filtered_count INTEGER DEFAULT 0;
ALTER TABLE plugin_store_source ADD COLUMN validation_truncated INTEGER DEFAULT 0;
ALTER TABLE plugin_store_source ADD COLUMN validation_status VARCHAR(20) DEFAULT 'IDLE';
ALTER TABLE plugin_store_source ADD COLUMN validation_progress INTEGER DEFAULT 0;
ALTER TABLE plugin_store_source ADD COLUMN validation_message VARCHAR(500);
ALTER TABLE plugin_store_source ADD COLUMN validation_done INTEGER DEFAULT 0;
ALTER TABLE plugin_store_source ADD COLUMN validation_total INTEGER DEFAULT 0;
ALTER TABLE plugin_store_source ADD COLUMN validation_run_id VARCHAR(64);
ALTER TABLE plugin_store_source ADD COLUMN validation_task_id VARCHAR(64);
ALTER TABLE plugin_store_source ADD COLUMN repo_generation BIGINT DEFAULT 0;
ALTER TABLE plugin_store_source ADD COLUMN filtered_summary TEXT;

ALTER TABLE plugin_store_asset ADD COLUMN plugin_id VARCHAR(100);
ALTER TABLE plugin_store_asset ADD COLUMN plugin_version VARCHAR(64);
ALTER TABLE plugin_store_asset ADD COLUMN plugin_name VARCHAR(255);
ALTER TABLE plugin_store_asset ADD COLUMN plugin_class VARCHAR(500);
ALTER TABLE plugin_store_asset ADD COLUMN game_code VARCHAR(100);
ALTER TABLE plugin_store_asset ADD COLUMN base_package VARCHAR(255);
ALTER TABLE plugin_store_asset ADD COLUMN plugin_provider VARCHAR(255);
ALTER TABLE plugin_store_asset ADD COLUMN has_ui INTEGER DEFAULT 0;
ALTER TABLE plugin_store_asset ADD COLUMN sha256 VARCHAR(64);
ALTER TABLE plugin_store_asset ADD COLUMN requires_text TEXT;

CREATE TABLE IF NOT EXISTS plugin_store_inspection (
    cache_key        VARCHAR(64) PRIMARY KEY,
    source_id        VARCHAR(64) NOT NULL,
    repo_generation  BIGINT NOT NULL DEFAULT 0,
    validator_version INTEGER NOT NULL,
    eligible         INTEGER NOT NULL,
    reason_code      VARCHAR(64),
    reason_message   VARCHAR(500),
    sha256           VARCHAR(64),
    plugin_id        VARCHAR(100),
    plugin_version   VARCHAR(64),
    plugin_name      VARCHAR(255),
    plugin_class     VARCHAR(500),
    game_code        VARCHAR(100),
    base_package     VARCHAR(255),
    plugin_provider  VARCHAR(255),
    has_ui           INTEGER DEFAULT 0,
    requires_text    TEXT,
    inspected_at     BIGINT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_plugin_store_inspection_source ON plugin_store_inspection(source_id, repo_generation);
