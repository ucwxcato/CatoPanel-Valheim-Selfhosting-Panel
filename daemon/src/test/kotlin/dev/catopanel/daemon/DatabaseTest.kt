package dev.catopanel.daemon

import dev.catopanel.daemon.db.PanelDatabase
import dev.catopanel.core.access.Scope
import dev.catopanel.daemon.db.Grants
import dev.catopanel.daemon.db.Users
import dev.catopanel.daemon.db.panelTables
import dev.catopanel.daemon.http.ProblemException
import dev.catopanel.daemon.security.Clock
import dev.catopanel.daemon.security.PasswordHasher
import dev.catopanel.daemon.service.AccessService
import dev.catopanel.daemon.service.Actor
import dev.catopanel.daemon.service.AdminException
import dev.catopanel.daemon.service.AdminService
import dev.catopanel.daemon.service.Client
import dev.catopanel.daemon.service.InviteService
import dev.catopanel.daemon.service.scopesVersion
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.core.AutoIncColumnType
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.IntegerColumnType
import org.jetbrains.exposed.v1.core.LongColumnType
import org.jetbrains.exposed.v1.core.TextColumnType
import org.jetbrains.exposed.v1.core.VarCharColumnType
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.Connection
import java.sql.ResultSet
import java.sql.SQLException
import kotlin.io.path.exists
import kotlin.io.path.getLastModifiedTime

/** The same tests on both databases, because the SQL must work on both. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class DatabaseTest {
    protected abstract fun config(): DatabaseConfig
    private lateinit var db: PanelDatabase

    @BeforeAll
    fun open() {
        db = PanelDatabase.open(config())
    }

    @AfterAll
    fun close() = db.close()

    private fun <T> connect(block: (Connection) -> T): T = db.dataSource.connection.use { c ->
        // Rolled back by the pool, so tests do not see each other's rows.
        c.autoCommit = false
        block(c)
    }

    private fun Connection.run(sql: String) = createStatement().use { it.execute(sql) }
    private fun ResultSet.rows(block: (ResultSet) -> String): List<String> = use { buildList { while (next()) add(block(this@rows)) } }

    private fun typeName(column: Column<*>): String {
        val type = column.columnType.let { if (it is AutoIncColumnType<*>) it.delegate else it }
        return when (type) {
            is VarCharColumnType -> "varchar(${type.colLength})"
            is TextColumnType -> "text"
            is LongColumnType -> "bigint"
            is IntegerColumnType -> "integer"
            else -> error("Unexpected type $type")
        }
    }

    private fun typeName(name: String, size: Int) = when (val n = name.lowercase().substringBefore('(')) {
        "varchar" -> "varchar($size)"
        "int8" -> "bigint"
        "int4" -> "integer"
        else -> n
    }

    @Test
    fun `Exposed tables match the migrated schema`() = connect { c ->
        val meta = c.metaData
        val tables = meta.getTables(null, c.schema, "%", arrayOf("TABLE")).rows { it.getString("TABLE_NAME") }
            .filterNot { it.startsWith("flyway_") || it.startsWith("sqlite_") }
        assertEquals(panelTables.map { it.tableName }.sorted(), tables.sorted())

        for (table in panelTables) {
            val name = table.tableName
            val columns = meta.getColumns(null, c.schema, name, "%").rows {
                val type = typeName(it.getString("TYPE_NAME"), it.getInt("COLUMN_SIZE"))
                "${it.getString("COLUMN_NAME")} $type nullable=${it.getInt("NULLABLE") == 1}"
            }
            assertEquals(table.columns.map { "${it.name} ${typeName(it)} nullable=${it.columnType.nullable}" }.sorted(), columns.sorted(), name)

            val keys = meta.getPrimaryKeys(null, c.schema, name).rows { it.getString("COLUMN_NAME") }
            assertEquals(table.primaryKey!!.columns.map { it.name }.sorted(), keys.sorted(), "$name primary key")

            val foreign = meta.getImportedKeys(null, c.schema, name).rows {
                "${it.getString("FKCOLUMN_NAME")}->${it.getString("PKTABLE_NAME")}.${it.getString("PKCOLUMN_NAME")} rule=${it.getInt("DELETE_RULE")}"
            }
            val expected = table.columns.mapNotNull { col ->
                col.referee?.let { "${col.name}->${it.table.tableName}.${it.name} rule=${java.sql.DatabaseMetaData.importedKeyCascade}" }
            }
            assertEquals(expected.sorted(), foreign.sorted(), "$name foreign keys")
        }
    }

    @Test
    fun `opening again changes nothing`() = PanelDatabase.open(config()).close()

    @Test
    fun `usernames that look the same are one account`() = runBlocking {
        val admin = AdminService(db, PasswordHasher(memoryKb = 64, iterations = 1))
        admin.createOwner("Astrid", "seven quiet ravens")
        for (same in listOf("aSTRID", "Ａstrid")) {
            assertThrows(AdminException::class.java) { runBlocking { admin.createOwner(same, "seven quiet ravens") } }
        }
        assertTrue(db.isReady())
    }

    /** Repeated, because a race does not show every time. */
    @Test
    fun `two admins removing each other at the same moment leave one`() = runBlocking {
        val access = AccessService(db, Clock())
        val version = scopesVersion(setOf(Scope.ADMIN))
        repeat(25) { round ->
            db.query { Users.deleteAll(); Grants.deleteAll() }
            val actors = listOf("a", "b").map { name ->
                val id = db.query { InviteService.createUser("$name$round", "h", 1).also { AccessService.addGrants(null, it, null, setOf(Scope.ADMIN), 1) } }
                Actor(id, name, "", "", 0, Client("127.0.0.1", null, "r"))
            }
            val results = listOf(actors, actors.reversed()).mapIndexed { i, (me, other) ->
                async {
                    runCatching {
                        if (i == round % 2) access.setGlobalGrants(me, other.userId, version, emptySet()) else access.setDisabled(me, other.userId, true)
                    }
                }
            }.awaitAll()
            assertEquals(1, results.count { it.isSuccess }, "$results")
            assertTrue(results.any { it.exceptionOrNull() is ProblemException }, "$results")
        }
        db.query { Users.deleteAll() }
        Unit
    }

    private fun Connection.seed() {
        run("INSERT INTO users VALUES ('u1', 'a', 'a', 'h', NULL, 1, 1)")
        run("INSERT INTO servers VALUES ('s1', 'One', 'STOPPED', 'INSTALLED', 1, NULL, 1, NULL)")
        run("INSERT INTO servers VALUES ('s2', 'Two', 'STOPPED', 'INSTALLED', 1, NULL, 1, NULL)")
    }

    private fun refused(vararg before: String, sql: String) = connect { c ->
        c.seed()
        before.forEach { c.run(it) }
        assertThrows(SQLException::class.java, { c.run(sql) }, sql)
        c.rollback()
    }

    @Test
    fun `duplicate grants are refused, global ones too`() {
        refused("INSERT INTO grants VALUES ('g1', 'u1', NULL, 'admin', NULL, 1)", sql = "INSERT INTO grants VALUES ('g2', 'u1', NULL, 'admin', NULL, 1)")
        refused("INSERT INTO grants VALUES ('g1', 'u1', 's1', 'server.view', NULL, 1)", sql = "INSERT INTO grants VALUES ('g2', 'u1', 's1', 'server.view', NULL, 1)")
    }

    @Test
    fun `two servers cannot share a port`() =
        refused("INSERT INTO server_ports VALUES (2457, 's1')", sql = "INSERT INTO server_ports VALUES (2457, 's2')")

    @Test
    fun `a server has one running operation at most`() {
        val done = "INSERT INTO operations VALUES ('o0', 's1', 'START', 'SUCCEEDED', NULL, '{}', NULL, 1, 2)"
        refused(done, "INSERT INTO operations VALUES ('o1', 's1', 'START', 'ACTIVE', NULL, '{}', NULL, 1, NULL)", sql = "INSERT INTO operations VALUES ('o2', 's1', 'STOP', 'ACTIVE', NULL, '{}', NULL, 1, NULL)")
    }

    @Test
    fun `history cannot be rewritten`() {
        refused("INSERT INTO audit_events VALUES ('a1', 1, 'u1', 'a', NULL, 's1', 'server.start', NULL, 'OK', '{}', 'r1')", sql = "UPDATE audit_events SET outcome = 'DENIED'")
        refused("INSERT INTO settings_revisions VALUES ('s1', 1, 1, '{}', 'x', 'u1', 1)", sql = "UPDATE settings_revisions SET settings_json = '[]'")
    }

    @Test
    fun `deleting a user removes access but keeps the audit trail`() = connect { c ->
        c.seed()
        c.run("INSERT INTO grants VALUES ('g1', 'u1', 's1', 'server.view', NULL, 1)")
        c.run("INSERT INTO sessions VALUES ('h1', 'u1', 'c', 1, 1, 1, 2, NULL, NULL)")
        c.run("INSERT INTO audit_events VALUES ('a1', 1, 'u1', 'a', NULL, 's1', 'server.start', NULL, 'OK', '{}', 'r1')")
        c.run("DELETE FROM users WHERE id = 'u1'")
        fun count(table: String, user: String) = c.createStatement().executeQuery("SELECT count(*) FROM $table WHERE $user = 'u1'").rows { it.getString(1) }.single()
        assertEquals(listOf("0", "0", "1"), listOf(count("grants", "user_id"), count("sessions", "user_id"), count("audit_events", "actor_id")))
        c.rollback()
    }

    @Test
    fun `an unknown server is refused`() = refused(sql = "INSERT INTO server_ports VALUES (3000, 'nope')")
}

class SqliteDatabaseTest : DatabaseTest() {
    override fun config() = DatabaseConfig("jdbc:sqlite:${dir.resolve("panel.db")}")

    companion object {
        // Static, because the database opens before instance fields are filled in.
        @TempDir
        lateinit var dir: Path
    }

    private fun sql(config: DatabaseConfig, vararg statements: String) = java.sql.DriverManager.getConnection(config.url).use { c -> c.createStatement().use { s -> statements.forEach { s.execute(it) } } }

    @Test
    fun `a copy is kept before a new version changes the tables, and only then`() {
        val config = DatabaseConfig("jdbc:sqlite:${dir.resolve("old.db")}")
        val copy = dir.resolve("backups/before-dev.db")
        PanelDatabase.open(config).close()
        assertFalse(copy.exists(), "a new database needs no copy")
        // As it was before the last migration.
        sql(config, "DROP INDEX ix_audit_events_at", "DELETE FROM flyway_schema_history WHERE version = '5'", "INSERT INTO users VALUES ('u1', 'a', 'a', 'h', NULL, 1, 1)")
        PanelDatabase.open(config).close()
        assertTrue(copy.exists())
        java.sql.DriverManager.getConnection("jdbc:sqlite:$copy").use { c ->
            fun one(sql: String) = c.createStatement().use { it.executeQuery(sql).use { r -> r.next(); r.getString(1) } }
            assertEquals("a", one("SELECT username FROM users"))
            assertEquals("4", one("SELECT max(CAST(version AS INTEGER)) FROM flyway_schema_history"))
        }
        val first = copy.getLastModifiedTime()
        PanelDatabase.open(config).close()
        assertEquals(first, copy.getLastModifiedTime())
    }

    @Test
    fun `a database from a newer version is refused and left alone`() {
        val config = DatabaseConfig("jdbc:sqlite:${dir.resolve("future.db")}")
        PanelDatabase.open(config).close()
        sql(config, "INSERT INTO flyway_schema_history SELECT 99, '99', 'later', type, 'V99__later.sql', checksum, installed_by, installed_on, 1, 1 FROM flyway_schema_history WHERE version = '1'")
        assertThrows(ConfigException::class.java) { PanelDatabase.open(config) }
    }
}

class PostgresDatabaseTest : DatabaseTest() {
    private val server by lazy { EmbeddedPostgres.start() }

    override fun config() = DatabaseConfig(server.getJdbcUrl("postgres", "postgres"), "postgres", "postgres")

    @AfterAll
    fun stop() = server.close()
}
