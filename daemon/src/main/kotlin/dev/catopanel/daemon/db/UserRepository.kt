package dev.catopanel.daemon.db

import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.text.Normalizer
import java.util.Locale

data class User(val id: String, val username: String, val passwordHash: String, val disabledAt: Long?, val createdAt: Long) {
    override fun toString() = "User(id=$id, username=$username)"
}

/** Two names that look the same must not be two accounts. */
fun normalizeUsername(name: String): String = Normalizer.normalize(name.trim(), Normalizer.Form.NFKC).lowercase(Locale.ROOT)

class UserRepository(private val db: PanelDatabase) {
    suspend fun create(user: User) {
        db.query {
            Users.insert {
                it[id] = user.id
                it[username] = user.username
                it[usernameNorm] = normalizeUsername(user.username)
                it[passwordHash] = user.passwordHash
                it[disabledAt] = user.disabledAt
                it[createdAt] = user.createdAt
                it[updatedAt] = user.createdAt
            }
        }
    }

    suspend fun findByUsername(name: String): User? = db.query {
        Users.selectAll().where { Users.usernameNorm eq normalizeUsername(name) }.singleOrNull()?.toUser()
    }

    private fun ResultRow.toUser() =
        User(this[Users.id], this[Users.username], this[Users.passwordHash], this[Users.disabledAt], this[Users.createdAt])
}
