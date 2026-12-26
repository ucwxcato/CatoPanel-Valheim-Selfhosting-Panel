package dev.catopanel.daemon.db

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import dev.catopanel.daemon.ConfigException
import dev.catopanel.daemon.DatabaseConfig
import dev.catopanel.daemon.VERSION
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.flywaydb.core.Flyway
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.sql.Connection
import java.sql.SQLException
import javax.sql.DataSource

class PanelDatabase private constructor(private val pool: HikariDataSource) : AutoCloseable {
    val dataSource: DataSource get() = pool
    private val exposed = Database.connect(pool)

    /** Runs [block] off the request threads, because JDBC blocks. */
    suspend fun <T> query(block: JdbcTransaction.() -> T): T =
        withContext(Dispatchers.IO) { transaction(exposed) { block() } }

    suspend fun isReady(): Boolean = withContext(Dispatchers.IO) {
        try {
            pool.connection.use { it.isValid(2) }
        } catch (_: SQLException) {
            false
        }
    }

    override fun close() = pool.close()

    companion object {
        fun open(config: DatabaseConfig): PanelDatabase {
            val sqlite = config.url.startsWith("jdbc:sqlite:")
            val pool = HikariDataSource(HikariConfig().apply {
                jdbcUrl = config.url
                username = config.username
                password = config.password
                poolName = "panel"
                connectionTimeout = 5_000
                transactionIsolation = "TRANSACTION_SERIALIZABLE"
                if (sqlite) {
                    // SQLite allows one writer. One connection queues work here instead of failing with SQLITE_BUSY.
                    maximumPoolSize = 1
                    addDataSourceProperty("foreign_keys", "true")
                    addDataSourceProperty("journal_mode", "WAL")
                    addDataSourceProperty("busy_timeout", "5000")
                } else {
                    maximumPoolSize = 8
                }
            })
            try {
                val flyway = Flyway.configure().dataSource(pool)
                    .locations("classpath:db/migration/common", "classpath:db/migration/${if (sqlite) "sqlite" else "postgresql"}")
                    .load()
                val info = flyway.info()
                // An older panel would write rows that the newer one misunderstands.
                if (info.applied().any { it.state.name.startsWith("FUTURE") }) {
                    throw ConfigException("The database was already changed by a newer CatoPanel. Install that version again, or go back with install.sh --rollback.")
                }
                val used = info.current()
                if (sqlite && used != null && info.pending().isNotEmpty()) backUpBefore(pool, Path.of(config.url.removePrefix("jdbc:sqlite:").substringBefore('?')))
                flyway.migrate()
            } catch (e: Exception) {
                pool.close()
                throw e
            }
            return PanelDatabase(pool)
        }

        /** A new version may change the tables, and nothing can change them back. The copy is what a rollback uses. */
        private fun backUpBefore(source: DataSource, file: Path) {
            val folder = Files.createDirectories(file.toAbsolutePath().resolveSibling("backups"))
            val copy = folder.resolve("before-$VERSION.db")
            // A second try after a failed upgrade must not replace the good copy with a half changed one.
            if (Files.exists(copy)) return
            val unfinished = folder.resolve("before-$VERSION.db.part")
            Files.deleteIfExists(unfinished)
            source.connection.use { copyTo(it, unfinished) }
            Files.move(unfinished, copy, StandardCopyOption.ATOMIC_MOVE)
            LoggerFactory.getLogger(PanelDatabase::class.java).info("Copied the database to {} before changing it for this version", copy)
        }

        /** A whole and consistent SQLite file, also while the panel writes. [target] must not exist. */
        fun copyTo(source: Connection, target: Path) = source.prepareStatement("VACUUM INTO ?").use {
            it.setString(1, target.toString())
            val _ = it.execute()
        }
    }
}
