-- Portable subset of SQLite and PostgreSQL. Times are epoch milliseconds; JSON is text.

CREATE TABLE users (
    id            VARCHAR(36)  NOT NULL PRIMARY KEY,
    username      VARCHAR(64)  NOT NULL,
    username_norm VARCHAR(64)  NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    disabled_at   BIGINT,
    created_at    BIGINT       NOT NULL,
    updated_at    BIGINT       NOT NULL,
    CONSTRAINT uq_users_username_norm UNIQUE (username_norm)
);

CREATE TABLE user_totp (
    user_id        VARCHAR(36) NOT NULL PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    secret_enc     TEXT        NOT NULL,
    confirmed_at   BIGINT,
    last_used_step BIGINT      NOT NULL
);

CREATE TABLE recovery_codes (
    id        VARCHAR(36) NOT NULL PRIMARY KEY,
    user_id   VARCHAR(36) NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    code_hash VARCHAR(64) NOT NULL,
    used_at   BIGINT,
    CONSTRAINT uq_recovery_codes_code_hash UNIQUE (code_hash)
);

CREATE TABLE login_challenges (
    id_hash    VARCHAR(64) NOT NULL PRIMARY KEY,
    user_id    VARCHAR(36) NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    attempts   INTEGER     NOT NULL,
    expires_at BIGINT      NOT NULL
);
CREATE INDEX ix_login_challenges_expires_at ON login_challenges (expires_at);

CREATE TABLE sessions (
    id_hash      VARCHAR(64) NOT NULL PRIMARY KEY,
    user_id      VARCHAR(36) NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    csrf_hash    VARCHAR(64) NOT NULL,
    created_at   BIGINT      NOT NULL,
    reauth_at    BIGINT      NOT NULL,
    last_seen_at BIGINT      NOT NULL,
    expires_at   BIGINT      NOT NULL,
    ip           VARCHAR(45),
    user_agent   VARCHAR(255)
);
CREATE INDEX ix_sessions_expires_at ON sessions (expires_at);

CREATE TABLE servers (
    id               VARCHAR(12) NOT NULL PRIMARY KEY,
    display_name     VARCHAR(64) NOT NULL,
    desired_state    VARCHAR(16) NOT NULL,
    install_state    VARCHAR(16) NOT NULL,
    draft_revision   INTEGER     NOT NULL,
    applied_revision INTEGER,
    created_at       BIGINT      NOT NULL,
    deleted_at       BIGINT
);

-- One row for each of port and port + 1, so overlaps cannot be stored.
CREATE TABLE server_ports (
    port      INTEGER     NOT NULL PRIMARY KEY,
    server_id VARCHAR(12) NOT NULL REFERENCES servers (id) ON DELETE CASCADE
);

CREATE TABLE grants (
    id         VARCHAR(36) NOT NULL PRIMARY KEY,
    user_id    VARCHAR(36) NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    server_id  VARCHAR(12) REFERENCES servers (id) ON DELETE CASCADE,
    scope      VARCHAR(64) NOT NULL,
    granted_by VARCHAR(36),
    created_at BIGINT      NOT NULL
);
-- NULLs are distinct in a plain unique index, so global grants need their own.
CREATE UNIQUE INDEX uq_grants_global ON grants (user_id, scope) WHERE server_id IS NULL;
CREATE UNIQUE INDEX uq_grants_server ON grants (user_id, server_id, scope) WHERE server_id IS NOT NULL;

CREATE TABLE invites (
    id          VARCHAR(36) NOT NULL PRIMARY KEY,
    token_hash  VARCHAR(64) NOT NULL,
    server_id   VARCHAR(12) REFERENCES servers (id) ON DELETE CASCADE,
    scopes_json TEXT        NOT NULL,
    created_by  VARCHAR(36) NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    expires_at  BIGINT      NOT NULL,
    accepted_by VARCHAR(36),
    accepted_at BIGINT,
    revoked_at  BIGINT,
    CONSTRAINT uq_invites_token_hash UNIQUE (token_hash)
);

CREATE TABLE settings_revisions (
    server_id      VARCHAR(12) NOT NULL REFERENCES servers (id) ON DELETE CASCADE,
    revision       INTEGER     NOT NULL,
    schema_version INTEGER     NOT NULL,
    settings_json  TEXT        NOT NULL,
    password_enc   TEXT        NOT NULL,
    author_id      VARCHAR(36),
    created_at     BIGINT      NOT NULL,
    PRIMARY KEY (server_id, revision)
);

CREATE TABLE launch_snapshots (
    id                 VARCHAR(36) NOT NULL PRIMARY KEY,
    server_id          VARCHAR(12) NOT NULL REFERENCES servers (id) ON DELETE CASCADE,
    revision           INTEGER     NOT NULL,
    launch_hmac        VARCHAR(64) NOT NULL,
    redacted_json      TEXT        NOT NULL,
    mod_fingerprint    VARCHAR(64) NOT NULL,
    config_fingerprint VARCHAR(64) NOT NULL,
    started_at         BIGINT      NOT NULL
);
CREATE INDEX ix_launch_snapshots_server ON launch_snapshots (server_id, started_at);

CREATE TABLE mods (
    id             VARCHAR(36)  NOT NULL PRIMARY KEY,
    server_id      VARCHAR(12)  NOT NULL REFERENCES servers (id) ON DELETE CASCADE,
    package_key    VARCHAR(255) NOT NULL,
    namespace      VARCHAR(128),
    name           VARCHAR(128) NOT NULL,
    version        VARCHAR(32),
    source         VARCHAR(16)  NOT NULL,
    archive_sha256 VARCHAR(64),
    state          VARCHAR(16)  NOT NULL,
    client_label   VARCHAR(16)  NOT NULL,
    label_override VARCHAR(16),
    installed_by   VARCHAR(36),
    installed_at   BIGINT       NOT NULL,
    CONSTRAINT uq_mods_package UNIQUE (server_id, package_key)
);

CREATE TABLE mod_files (
    mod_id VARCHAR(36)   NOT NULL REFERENCES mods (id) ON DELETE CASCADE,
    path   VARCHAR(1024) NOT NULL,
    sha256 VARCHAR(64)   NOT NULL,
    size   BIGINT        NOT NULL,
    kind   VARCHAR(16)   NOT NULL,
    PRIMARY KEY (mod_id, path)
);

CREATE TABLE mod_dependencies (
    mod_id      VARCHAR(36)  NOT NULL REFERENCES mods (id) ON DELETE CASCADE,
    package_key VARCHAR(255) NOT NULL,
    min_version VARCHAR(32)  NOT NULL,
    PRIMARY KEY (mod_id, package_key)
);

CREATE TABLE file_versions (
    id         VARCHAR(36)   NOT NULL PRIMARY KEY,
    server_id  VARCHAR(12)   NOT NULL REFERENCES servers (id) ON DELETE CASCADE,
    path       VARCHAR(1024) NOT NULL,
    sha256     VARCHAR(64)   NOT NULL,
    content    TEXT          NOT NULL,
    author_id  VARCHAR(36),
    created_at BIGINT        NOT NULL
);
CREATE INDEX ix_file_versions_path ON file_versions (server_id, path, created_at);

CREATE TABLE sftp_credentials (
    user_id      VARCHAR(36) NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    server_id    VARCHAR(12) NOT NULL REFERENCES servers (id) ON DELETE CASCADE,
    secret_hash  VARCHAR(64) NOT NULL,
    created_at   BIGINT      NOT NULL,
    last_used_at BIGINT,
    PRIMARY KEY (user_id, server_id)
);

CREATE TABLE operations (
    id          VARCHAR(36) NOT NULL PRIMARY KEY,
    server_id   VARCHAR(12) NOT NULL REFERENCES servers (id) ON DELETE CASCADE,
    kind        VARCHAR(32) NOT NULL,
    state       VARCHAR(16) NOT NULL,
    phase       VARCHAR(32),
    detail_json TEXT        NOT NULL,
    actor_id    VARCHAR(36),
    started_at  BIGINT      NOT NULL,
    finished_at BIGINT
);
CREATE UNIQUE INDEX uq_operations_active ON operations (server_id) WHERE finished_at IS NULL;

-- No foreign keys: an audit row must outlive the user and server it names.
CREATE TABLE audit_events (
    id         VARCHAR(36)   NOT NULL PRIMARY KEY,
    at         BIGINT        NOT NULL,
    actor_id   VARCHAR(36),
    actor_name VARCHAR(64)   NOT NULL,
    ip         VARCHAR(45),
    server_id  VARCHAR(12),
    action     VARCHAR(64)   NOT NULL,
    target     VARCHAR(1024),
    outcome    VARCHAR(16)   NOT NULL,
    diff_json  TEXT          NOT NULL,
    request_id VARCHAR(36)   NOT NULL
);
CREATE INDEX ix_audit_events_server ON audit_events (server_id, at);

CREATE TABLE panel_state (
    key   VARCHAR(64) NOT NULL PRIMARY KEY,
    value TEXT        NOT NULL
);
