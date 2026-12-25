package dev.catopanel.core.access

/** Permissions as stored and sent. contracts/openapi.yaml lists the same IDs, and a test compares them. */
enum class Scope(val id: String, val perServer: Boolean) {
    ADMIN("admin", false),
    SERVERS_CREATE("servers.create", false),
    USERS_VIEW("users.view", false),
    USERS_MANAGE("users.manage", false),
    AUDIT_VIEW("audit.view", false),

    SERVER_VIEW("server.view", true),
    SERVER_ADMIN("server.admin", true),
    SERVER_CONSOLE_VIEW("server.console.view", true),
    SERVER_START("server.start", true),
    SERVER_STOP("server.stop", true),
    SERVER_KILL("server.kill", true),
    SERVER_INSTALL("server.install", true),
    SERVER_SETTINGS_VIEW("server.settings.view", true),
    SERVER_SETTINGS_EDIT("server.settings.edit", true),
    SERVER_SECRETS_VIEW("server.secrets.view", true),
    SERVER_LISTS_VIEW("server.lists.view", true),
    SERVER_LISTS_EDIT("server.lists.edit", true),
    SERVER_FILES_VIEW("server.files.view", true),
    SERVER_FILES_EDIT("server.files.edit", true),
    SERVER_SFTP("server.sftp", true),
    SERVER_MODS_VIEW("server.mods.view", true),

    /** Lets the holder run any code as the game's user. No other scope may allow the same. */
    SERVER_MODS_MANAGE("server.mods.manage", true),
    SERVER_USERS_VIEW("server.users.view", true),
    SERVER_USERS_MANAGE("server.users.manage", true),
    SERVER_AUDIT_VIEW("server.audit.view", true),
    SERVER_DELETE("server.delete", true),
    ;

    companion object {
        private val byId = entries.associateBy { it.id }
        fun of(id: String): Scope? = byId[id]
    }
}

/** Starting points for the permission form. Only the scopes are stored, so changing one here changes no user. */
enum class RolePreset(val label: String, val scopes: Set<Scope>) {
    VIEWER("Viewer", setOf(Scope.SERVER_VIEW, Scope.SERVER_CONSOLE_VIEW)),
    MODERATOR("Moderator", VIEWER.scopes + setOf(Scope.SERVER_LISTS_VIEW, Scope.SERVER_LISTS_EDIT)),
    OPERATOR(
        "Operator",
        MODERATOR.scopes + setOf(
            Scope.SERVER_START, Scope.SERVER_STOP, Scope.SERVER_INSTALL, Scope.SERVER_SETTINGS_VIEW, Scope.SERVER_AUDIT_VIEW,
        ),
    ),
    MANAGER(
        "Manager",
        OPERATOR.scopes + setOf(
            Scope.SERVER_SETTINGS_EDIT, Scope.SERVER_FILES_VIEW, Scope.SERVER_FILES_EDIT, Scope.SERVER_SFTP,
            Scope.SERVER_MODS_VIEW, Scope.SERVER_MODS_MANAGE, Scope.SERVER_USERS_VIEW,
        ),
    ),
    SERVER_ADMIN("Server admin", setOf(Scope.SERVER_ADMIN, Scope.SERVER_VIEW)),
}
