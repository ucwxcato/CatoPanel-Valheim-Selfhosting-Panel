package dev.catopanel.daemon.db

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

// Mirrors db/migration. Flyway owns the schema; SchemaTest fails if the two differ.

object Users : Table("users") {
    val id = varchar("id", 36)
    val username = varchar("username", 64)
    val usernameNorm = varchar("username_norm", 64)
    val passwordHash = varchar("password_hash", 255)
    val disabledAt = long("disabled_at").nullable()
    val createdAt = long("created_at")
    val updatedAt = long("updated_at")
    override val primaryKey = PrimaryKey(id)
    init { uniqueIndex("uq_users_username_norm", usernameNorm) }
}

object UserTotp : Table("user_totp") {
    val userId = varchar("user_id", 36).references(Users.id, onDelete = ReferenceOption.CASCADE)
    val secretEnc = text("secret_enc")
    val confirmedAt = long("confirmed_at").nullable()
    val lastUsedStep = long("last_used_step")
    override val primaryKey = PrimaryKey(userId)
}

object RecoveryCodes : Table("recovery_codes") {
    val id = varchar("id", 36)
    val userId = varchar("user_id", 36).references(Users.id, onDelete = ReferenceOption.CASCADE)
    val codeHash = varchar("code_hash", 64)
    val usedAt = long("used_at").nullable()
    override val primaryKey = PrimaryKey(id)
    init { uniqueIndex("uq_recovery_codes_code_hash", codeHash) }
}

object LoginChallenges : Table("login_challenges") {
    val idHash = varchar("id_hash", 64)
    val userId = varchar("user_id", 36).references(Users.id, onDelete = ReferenceOption.CASCADE)
    val attempts = integer("attempts")
    val expiresAt = long("expires_at")
    override val primaryKey = PrimaryKey(idHash)
}

object Sessions : Table("sessions") {
    val idHash = varchar("id_hash", 64)
    val userId = varchar("user_id", 36).references(Users.id, onDelete = ReferenceOption.CASCADE)
    val csrfHash = varchar("csrf_hash", 64)
    val createdAt = long("created_at")
    val reauthAt = long("reauth_at")
    val lastSeenAt = long("last_seen_at")
    val expiresAt = long("expires_at")
    val ip = varchar("ip", 45).nullable()
    val userAgent = varchar("user_agent", 255).nullable()
    override val primaryKey = PrimaryKey(idHash)
}

object Servers : Table("servers") {
    val id = varchar("id", 12)
    val displayName = varchar("display_name", 64)
    val desiredState = varchar("desired_state", 16)
    val installState = varchar("install_state", 16)
    val draftRevision = integer("draft_revision")
    val appliedRevision = integer("applied_revision").nullable()
    val createdAt = long("created_at")
    val deletedAt = long("deleted_at").nullable()
    override val primaryKey = PrimaryKey(id)
}

object ServerPorts : Table("server_ports") {
    val port = integer("port")
    val serverId = varchar("server_id", 12).references(Servers.id, onDelete = ReferenceOption.CASCADE)
    override val primaryKey = PrimaryKey(port)
}

object Grants : Table("grants") {
    val id = varchar("id", 36)
    val userId = varchar("user_id", 36).references(Users.id, onDelete = ReferenceOption.CASCADE)
    val serverId = varchar("server_id", 12).references(Servers.id, onDelete = ReferenceOption.CASCADE).nullable()
    val scope = varchar("scope", 64)
    val grantedBy = varchar("granted_by", 36).nullable()
    val createdAt = long("created_at")
    override val primaryKey = PrimaryKey(id)
}

object Invites : Table("invites") {
    val id = varchar("id", 36)
    val tokenHash = varchar("token_hash", 64)
    val serverId = varchar("server_id", 12).references(Servers.id, onDelete = ReferenceOption.CASCADE).nullable()
    val scopesJson = text("scopes_json")
    val createdBy = varchar("created_by", 36).references(Users.id, onDelete = ReferenceOption.CASCADE)
    val expiresAt = long("expires_at")
    val acceptedBy = varchar("accepted_by", 36).nullable()
    val acceptedAt = long("accepted_at").nullable()
    val revokedAt = long("revoked_at").nullable()
    val label = varchar("label", 64)
    override val primaryKey = PrimaryKey(id)
    init { uniqueIndex("uq_invites_token_hash", tokenHash) }
}

object SettingsRevisions : Table("settings_revisions") {
    val serverId = varchar("server_id", 12).references(Servers.id, onDelete = ReferenceOption.CASCADE)
    val revision = integer("revision")
    val schemaVersion = integer("schema_version")
    val settingsJson = text("settings_json")
    val passwordEnc = text("password_enc")
    val authorId = varchar("author_id", 36).nullable()
    val createdAt = long("created_at")
    override val primaryKey = PrimaryKey(serverId, revision)
}

object LaunchSnapshots : Table("launch_snapshots") {
    val id = varchar("id", 36)
    val serverId = varchar("server_id", 12).references(Servers.id, onDelete = ReferenceOption.CASCADE)
    val revision = integer("revision")
    val launchHmac = varchar("launch_hmac", 64)
    val redactedJson = text("redacted_json")
    val modFingerprint = varchar("mod_fingerprint", 64)
    val configFingerprint = varchar("config_fingerprint", 64)
    val startedAt = long("started_at")
    override val primaryKey = PrimaryKey(id)
}

object Mods : Table("mods") {
    val id = varchar("id", 36)
    val serverId = varchar("server_id", 12).references(Servers.id, onDelete = ReferenceOption.CASCADE)
    val packageKey = varchar("package_key", 255)
    val namespace = varchar("namespace", 128).nullable()
    val name = varchar("name", 128)
    val version = varchar("version", 32).nullable()
    val sourceKind = varchar("source", 16) // `source` is taken by Exposed
    val archiveSha256 = varchar("archive_sha256", 64).nullable()
    val state = varchar("state", 16)
    val clientLabel = varchar("client_label", 16)
    val labelOverride = varchar("label_override", 16).nullable()
    val labelNote = varchar("label_note", 200)
    val installedBy = varchar("installed_by", 36).nullable()
    val installedAt = long("installed_at")
    override val primaryKey = PrimaryKey(id)
    init { uniqueIndex("uq_mods_package", serverId, packageKey) }
}

object ModFiles : Table("mod_files") {
    val modId = varchar("mod_id", 36).references(Mods.id, onDelete = ReferenceOption.CASCADE)
    val path = varchar("path", 1024)
    val sha256 = varchar("sha256", 64)
    val size = long("size")
    val kind = varchar("kind", 16)
    override val primaryKey = PrimaryKey(modId, path)
}

object ModDependencies : Table("mod_dependencies") {
    val modId = varchar("mod_id", 36).references(Mods.id, onDelete = ReferenceOption.CASCADE)
    val packageKey = varchar("package_key", 255)
    val minVersion = varchar("min_version", 32)
    override val primaryKey = PrimaryKey(modId, packageKey)
}

object FileVersions : Table("file_versions") {
    val id = varchar("id", 36)
    val serverId = varchar("server_id", 12).references(Servers.id, onDelete = ReferenceOption.CASCADE)
    val path = varchar("path", 1024)
    val sha256 = varchar("sha256", 64)
    val content = text("content")
    val authorId = varchar("author_id", 36).nullable()
    val createdAt = long("created_at")
    override val primaryKey = PrimaryKey(id)
}

object SftpCredentials : Table("sftp_credentials") {
    val userId = varchar("user_id", 36).references(Users.id, onDelete = ReferenceOption.CASCADE)
    val serverId = varchar("server_id", 12).references(Servers.id, onDelete = ReferenceOption.CASCADE)
    val secretHash = varchar("secret_hash", 64)
    val createdAt = long("created_at")
    val lastUsedAt = long("last_used_at").nullable()
    override val primaryKey = PrimaryKey(userId, serverId)
}

object Operations : Table("operations") {
    val id = varchar("id", 36)
    val serverId = varchar("server_id", 12).references(Servers.id, onDelete = ReferenceOption.CASCADE)
    val kind = varchar("kind", 32)
    val state = varchar("state", 16)
    val phase = varchar("phase", 32).nullable()
    val detailJson = text("detail_json")
    val actorId = varchar("actor_id", 36).nullable()
    val startedAt = long("started_at")
    val finishedAt = long("finished_at").nullable()
    override val primaryKey = PrimaryKey(id)
}

object AuditEvents : Table("audit_events") {
    val id = varchar("id", 36)
    val at = long("at")
    val actorId = varchar("actor_id", 36).nullable()
    val actorName = varchar("actor_name", 64)
    val ip = varchar("ip", 45).nullable()
    val serverId = varchar("server_id", 12).nullable()
    val action = varchar("action", 64)
    val target = varchar("target", 1024).nullable()
    val outcome = varchar("outcome", 16)
    val diffJson = text("diff_json")
    val requestId = varchar("request_id", 36)
    override val primaryKey = PrimaryKey(id)
}

object PanelState : Table("panel_state") {
    val key = varchar("key", 64)
    val value = text("value")
    override val primaryKey = PrimaryKey(key)
}

val panelTables = listOf(
    Users,
    UserTotp,
    RecoveryCodes,
    LoginChallenges,
    Sessions,
    Servers,
    ServerPorts,
    Grants,
    Invites,
    SettingsRevisions,
    LaunchSnapshots,
    Mods,
    ModFiles,
    ModDependencies,
    FileVersions,
    SftpCredentials,
    Operations,
    AuditEvents,
    PanelState,
)
