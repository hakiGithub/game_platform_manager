-- V1.12: 平台插件商店（ADR-0038）
CREATE TABLE IF NOT EXISTS plugin_store_source (
    id               VARCHAR(64) PRIMARY KEY,
    name             VARCHAR(100) NOT NULL,
    provider         VARCHAR(16) NOT NULL,
    repo_url         VARCHAR(500) NOT NULL,
    repo_owner       VARCHAR(100) NOT NULL,
    repo_name        VARCHAR(100) NOT NULL,
    token_encrypted  TEXT,
    enabled          INTEGER DEFAULT 1,
    last_success_at  BIGINT,
    last_attempt_at  BIGINT,
    last_error       TEXT,
    cached_asset_count INTEGER DEFAULT 0,
    truncated        INTEGER DEFAULT 0,
    create_time      BIGINT NOT NULL,
    update_time      BIGINT NOT NULL
);

CREATE TABLE IF NOT EXISTS plugin_store_asset (
    id               VARCHAR(64) PRIMARY KEY,
    source_id        VARCHAR(64) NOT NULL,
    release_id       VARCHAR(128),
    release_tag      VARCHAR(255),
    release_name     TEXT,
    prerelease       INTEGER DEFAULT 0,
    asset_id         VARCHAR(128),
    asset_name       VARCHAR(500) NOT NULL,
    size_bytes       BIGINT DEFAULT -1,
    content_type     VARCHAR(255),
    download_url     TEXT NOT NULL,
    published_at     BIGINT DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_plugin_store_asset_source ON plugin_store_asset(source_id);

CREATE TABLE IF NOT EXISTS plugin_store_installed (
    plugin_id        VARCHAR(100) PRIMARY KEY,
    version          VARCHAR(64) NOT NULL,
    plugin_name      VARCHAR(255),
    provider         VARCHAR(16),
    source_id        VARCHAR(64),
    source_name      VARCHAR(100),
    repo_url         VARCHAR(500),
    release_tag      VARCHAR(255),
    asset_id         VARCHAR(128),
    asset_name       VARCHAR(500),
    sha256           VARCHAR(64) NOT NULL,
    jar_name         VARCHAR(255) NOT NULL,
    installed_at     BIGINT NOT NULL,
    installed_by     VARCHAR(50)
);
