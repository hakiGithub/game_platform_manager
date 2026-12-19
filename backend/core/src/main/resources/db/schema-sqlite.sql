-- =====================================================
-- Game Platform Manager 数据库表结构
-- 数据库: SQLite
-- 版本: 1.1.0（ADR-0015 多方言拆分：本文件含历次迁移累积的最新完整列结构，
--       game_instance.game_code 与 plugin_info 扩展列原由迁移补齐，现并入建表；
--       任务中心/定时计划表仍由 db/migration/V1.5、V1.7 负责；
--       API 令牌表 api_token（ADR-0029）由 db/migration/V1.11 负责增量，本文件含最新结构）
-- =====================================================

-- =====================================================
-- 1. 用户表 (sys_user)
-- =====================================================
CREATE TABLE IF NOT EXISTS sys_user (
    id              INTEGER PRIMARY KEY AUTOINCREMENT,
    username        VARCHAR(50) NOT NULL UNIQUE,
    password_hash   VARCHAR(128) NOT NULL,
    jwt_secret      VARCHAR(256),
    last_login_time DATETIME,
    last_login_ip   VARCHAR(50),
    create_time     DATETIME DEFAULT (datetime('now', 'localtime')),
    update_time     DATETIME DEFAULT (datetime('now', 'localtime')),
    is_deleted      INTEGER DEFAULT 0,
    remark          TEXT
);

-- 用户表索引
CREATE INDEX IF NOT EXISTS idx_sys_user_username ON sys_user(username);
CREATE INDEX IF NOT EXISTS idx_sys_user_is_deleted ON sys_user(is_deleted);

-- =====================================================
-- 2. 主机信息表 (host_info)
-- =====================================================
CREATE TABLE IF NOT EXISTS host_info (
    id               INTEGER PRIMARY KEY AUTOINCREMENT,
    host_name        VARCHAR(100) NOT NULL,
    ip_address       VARCHAR(50) NOT NULL UNIQUE,
    ssh_port         INTEGER DEFAULT 22,
    ssh_user         VARCHAR(50) NOT NULL,
    ssh_password     TEXT,                        -- SSH密码(加密存储)
    ssh_private_key  TEXT,
    tags             TEXT,                        -- 标签(JSON数组格式)
    remark           TEXT,
    online_status    INTEGER DEFAULT 0,
    os_type          VARCHAR(50),                 -- 操作系统类型
    os_version       VARCHAR(100),                -- 操作系统版本
    cpu_cores        INTEGER,                     -- CPU核心数
    memory_mb        INTEGER,                     -- 内存大小(MB)
    disk_gb          INTEGER,                     -- 磁盘大小(GB)
    cpu_usage        DECIMAL(5,2),
    memory_usage     DECIMAL(5,2),
    disk_usage       DECIMAL(5,2),
    last_check_time  DATETIME,
    is_lan_host      BOOLEAN DEFAULT 0,              -- 是否局域网主机 0-否 1-是（平台代劳硬开关，详见 ADR-0004）
    create_time      DATETIME DEFAULT (datetime('now', 'localtime')),
    update_time      DATETIME DEFAULT (datetime('now', 'localtime')),
    is_deleted       INTEGER DEFAULT 0
);

-- 主机表索引
CREATE INDEX IF NOT EXISTS idx_host_info_ip_address ON host_info(ip_address);
CREATE INDEX IF NOT EXISTS idx_host_info_online_status ON host_info(online_status);
CREATE INDEX IF NOT EXISTS idx_host_info_is_deleted ON host_info(is_deleted);

-- =====================================================
-- 3. 游戏元数据表 (game_metadata)
-- =====================================================
CREATE TABLE IF NOT EXISTS game_metadata (
    id                    INTEGER PRIMARY KEY AUTOINCREMENT,
    game_name             VARCHAR(100) NOT NULL,
    game_code             VARCHAR(50) NOT NULL UNIQUE,
    description           TEXT,
    supported_deploy_types TEXT,  -- JSON数组: ["docker", "native"]
    default_port          INTEGER,
    environment_deps      TEXT,   -- JSON对象
    deploy_config         TEXT,   -- JSON对象
    custom_operations     TEXT,   -- JSON对象
    icon_url              VARCHAR(500),
    create_time           DATETIME DEFAULT (datetime('now', 'localtime')),
    update_time           DATETIME DEFAULT (datetime('now', 'localtime')),
    is_deleted            INTEGER DEFAULT 0,
    remark                TEXT
);

-- 游戏元数据表索引
CREATE INDEX IF NOT EXISTS idx_game_metadata_game_code ON game_metadata(game_code);
CREATE INDEX IF NOT EXISTS idx_game_metadata_is_deleted ON game_metadata(is_deleted);

-- =====================================================
-- 4. 游戏实例表 (game_instance)
-- =====================================================
CREATE TABLE IF NOT EXISTS game_instance (
    id              INTEGER PRIMARY KEY AUTOINCREMENT,
    instance_name   VARCHAR(100) NOT NULL,
    host_id         INTEGER NOT NULL,
    game_id         INTEGER NOT NULL,
    game_code       VARCHAR(64),            -- 游戏编码（原 V1.1 迁移补齐，现并入建表）
    deploy_type     VARCHAR(20) NOT NULL,  -- docker/native
    port_config     TEXT,                   -- JSON对象
    run_status      INTEGER DEFAULT 0,      -- 0-已停止 1-运行中 2-异常
    online_players  INTEGER DEFAULT 0,
    config_info     TEXT,                   -- JSON对象
    install_path    VARCHAR(500),
    start_command   TEXT,
    stop_command    TEXT,
    database_config TEXT,                   -- JSON对象
    save_path       VARCHAR(500),
    config_path     VARCHAR(500),
    last_backup_time DATETIME,
    runtime_metadata TEXT,                   -- JSON对象，存储运行时元数据
    create_time     DATETIME DEFAULT (datetime('now', 'localtime')),
    update_time     DATETIME DEFAULT (datetime('now', 'localtime')),
    is_deleted      INTEGER DEFAULT 0,
    remark          TEXT,
    FOREIGN KEY (host_id) REFERENCES host_info(id),
    FOREIGN KEY (game_id) REFERENCES game_metadata(id),
    UNIQUE(host_id, instance_name)
);

-- 游戏实例表索引
CREATE INDEX IF NOT EXISTS idx_game_instance_host_id ON game_instance(host_id);
CREATE INDEX IF NOT EXISTS idx_game_instance_game_id ON game_instance(game_id);
CREATE INDEX IF NOT EXISTS idx_game_instance_run_status ON game_instance(run_status);
CREATE INDEX IF NOT EXISTS idx_game_instance_is_deleted ON game_instance(is_deleted);

-- =====================================================
-- 5. 插件信息表 (plugin_info)
-- =====================================================
CREATE TABLE IF NOT EXISTS plugin_info (
    id               INTEGER PRIMARY KEY AUTOINCREMENT,
    plugin_id        VARCHAR(100) NOT NULL UNIQUE,
    plugin_name      VARCHAR(100) NOT NULL,
    version          VARCHAR(20) NOT NULL,
    status           INTEGER DEFAULT 0,  -- 0-禁用 1-启用
    description      TEXT,
    extension_points TEXT,              -- JSON对象
    config_schema    TEXT,              -- JSON对象
    plugin_type      VARCHAR(50),        -- 插件类型（原迁移补齐，现并入建表）
    game_code        VARCHAR(50),        -- 关联游戏编码（原迁移补齐，现并入建表）
    file_path        VARCHAR(500),       -- 插件 JAR 路径（原迁移补齐，现并入建表）
    runtime_state    VARCHAR(20),        -- 运行时状态（原迁移补齐，现并入建表）
    load_time        DATETIME,           -- 加载时间（原迁移补齐，现并入建表）
    start_time       DATETIME,           -- 启动时间（原迁移补齐，现并入建表）
    author           VARCHAR(100),
    create_time      DATETIME DEFAULT (datetime('now', 'localtime')),
    update_time      DATETIME DEFAULT (datetime('now', 'localtime')),
    is_deleted       INTEGER DEFAULT 0,
    remark           TEXT
);

-- 插件信息表索引
CREATE INDEX IF NOT EXISTS idx_plugin_info_plugin_id ON plugin_info(plugin_id);
CREATE INDEX IF NOT EXISTS idx_plugin_info_status ON plugin_info(status);
CREATE INDEX IF NOT EXISTS idx_plugin_info_is_deleted ON plugin_info(is_deleted);


-- =====================================================
-- 7. 备份记录表 (backup_record)
-- =====================================================
CREATE TABLE IF NOT EXISTS backup_record (
    id              INTEGER PRIMARY KEY AUTOINCREMENT,
    instance_id     INTEGER NOT NULL,
    backup_name     VARCHAR(200) NOT NULL,
    backup_type     VARCHAR(20) NOT NULL,  -- FULL-全量, INCREMENTAL-增量
    target_type     VARCHAR(20) NOT NULL,  -- DATABASE-数据库, FILES-文件
    database_type   VARCHAR(20),           -- MYSQL, POSTGRESQL, SQLITE
    file_size       BIGINT,
    file_path       VARCHAR(500),
    file_md5        VARCHAR(32),
    description     TEXT,
    status          INTEGER DEFAULT 0,     -- 0-备份中, 1-成功, 2-失败
    error_message   TEXT,
    backup_time     DATETIME,
    complete_time   DATETIME,
    progress        INTEGER DEFAULT 0,     -- 0-100
    source_path     VARCHAR(500),
    retry_count     INTEGER DEFAULT 0,
    create_time     DATETIME DEFAULT (datetime('now', 'localtime')),
    update_time     DATETIME DEFAULT (datetime('now', 'localtime')),
    is_deleted      INTEGER DEFAULT 0,
    remark          TEXT,
    FOREIGN KEY (instance_id) REFERENCES game_instance(id)
);

-- 备份记录表索引
CREATE INDEX IF NOT EXISTS idx_backup_record_instance_id ON backup_record(instance_id);
CREATE INDEX IF NOT EXISTS idx_backup_record_target_type ON backup_record(target_type);
CREATE INDEX IF NOT EXISTS idx_backup_record_status ON backup_record(status);
CREATE INDEX IF NOT EXISTS idx_backup_record_backup_time ON backup_record(backup_time);
CREATE INDEX IF NOT EXISTS idx_backup_record_is_deleted ON backup_record(is_deleted);

-- 系统设置表（SystemController 设置持久化，按 platform/ssh/docker 分组存储 JSON）
CREATE TABLE IF NOT EXISTS sys_setting (
  setting_group VARCHAR(50) PRIMARY KEY,
  setting_value TEXT NOT NULL
);

-- update_time 自动刷新触发器（SQLite 无 ON UPDATE 语义；MySQL 由列级 ON UPDATE 接管）
CREATE TRIGGER IF NOT EXISTS trg_host_info_update_time
AFTER UPDATE ON host_info
BEGIN
  UPDATE host_info SET update_time = datetime('now', 'localtime') WHERE id = NEW.id;
END;

CREATE TRIGGER IF NOT EXISTS trg_game_instance_update_time
AFTER UPDATE ON game_instance
BEGIN
  UPDATE game_instance SET update_time = datetime('now', 'localtime') WHERE id = NEW.id;
END;

CREATE TRIGGER IF NOT EXISTS trg_plugin_info_update_time
AFTER UPDATE ON plugin_info
BEGIN
  UPDATE plugin_info SET update_time = datetime('now', 'localtime') WHERE id = NEW.id;
END;

CREATE TRIGGER IF NOT EXISTS trg_backup_record_update_time
AFTER UPDATE ON backup_record
BEGIN
  UPDATE backup_record SET update_time = datetime('now', 'localtime') WHERE id = NEW.id;
END;

-- =====================================================
-- 10. API 令牌表 (api_token) — ADR-0029 长期可吊销凭证
-- =====================================================
CREATE TABLE IF NOT EXISTS api_token (
    id           INTEGER PRIMARY KEY AUTOINCREMENT,
    name         VARCHAR(100) NOT NULL,
    token_prefix VARCHAR(16)  NOT NULL,
    token_hash   VARCHAR(128) NOT NULL,
    scope        VARCHAR(20)  NOT NULL DEFAULT 'read',
    user_id      INTEGER      NOT NULL,
    expires_at   DATETIME,
    revoked      INTEGER      NOT NULL DEFAULT 0,
    revoked_at   DATETIME,
    last_used_at DATETIME,
    create_time  DATETIME DEFAULT (datetime('now', 'localtime')),
    -- 刻意不建 trg_api_token_update_time：节流写 last_used_at 不得刷新 update_time（ADR-0029 D6）
    update_time  DATETIME DEFAULT (datetime('now', 'localtime')),
    is_deleted   INTEGER DEFAULT 0,
    remark       TEXT,
    FOREIGN KEY (user_id) REFERENCES sys_user(id)
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_api_token_hash ON api_token(token_hash);
CREATE INDEX IF NOT EXISTS idx_api_token_user_id ON api_token(user_id);
CREATE INDEX IF NOT EXISTS idx_api_token_is_deleted ON api_token(is_deleted);

-- =====================================================
-- 11. 平台插件商店（ADR-0038）
-- =====================================================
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
    filtered_count   INTEGER DEFAULT 0,
    truncated        INTEGER DEFAULT 0,
    validation_truncated INTEGER DEFAULT 0,
    validation_status VARCHAR(20) DEFAULT 'IDLE',
    validation_progress INTEGER DEFAULT 0,
    validation_message VARCHAR(500),
    validation_done  INTEGER DEFAULT 0,
    validation_total INTEGER DEFAULT 0,
    validation_run_id VARCHAR(64),
    validation_task_id VARCHAR(64),
    repo_generation  BIGINT DEFAULT 0,
    filtered_summary TEXT,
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
    published_at     BIGINT DEFAULT 0,
    plugin_id        VARCHAR(100),
    plugin_version   VARCHAR(64),
    plugin_name      VARCHAR(255),
    plugin_class     VARCHAR(500),
    game_code        VARCHAR(100),
    base_package     VARCHAR(255),
    plugin_provider  VARCHAR(255),
    has_ui           INTEGER DEFAULT 0,
    sha256           VARCHAR(64),
    requires_text    TEXT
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
