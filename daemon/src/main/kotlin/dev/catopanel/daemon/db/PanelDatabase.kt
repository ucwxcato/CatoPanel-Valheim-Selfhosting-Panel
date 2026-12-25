package dev.catopanel.daemon.db

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import dev.catopanel.daemon.DatabaseConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.flywaydb.core.Flyway
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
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
                Flyway.configure().dataSource(pool)
                    .locations("classpath:db/migration/common", "classpath:db/migration/${if (sqlite) "sqlite" else "postgresql"}")
                    .load().migrate()
            } catch (e: Exception) {
                pool.close()
                throw e
            }
            return PanelDatabase(pool)
        }
    }
}
