package dev.catopanel.daemon.service

import dev.catopanel.core.access.Scope
import dev.catopanel.daemon.db.LoginChallenges
import dev.catopanel.daemon.db.PanelDatabase
import dev.catopanel.daemon.db.Sessions
import dev.catopanel.daemon.db.SftpCredentials
import dev.catopanel.daemon.db.Users
import dev.catopanel.daemon.security.PasswordHasher
import dev.catopanel.daemon.security.passwordProblem
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.util.UUID

class AdminException(message: String) : Exception(message)

/** What `ctl` does. It has no permission checks: whoever can read the key file and database already controls the panel. */
class AdminService(private val db: PanelDatabase, private val hasher: PasswordHasher, private val now: () -> Long = System::currentTimeMillis) {
    private val client = Client("local", null, UUID.randomUUID().toString())

    suspend fun createOwner(username: String, password: String) {
        usernameProblem(username)?.let { throw AdminException(it) }
        val hash = checkedHash(password, username)
        db.query {
            if (find(username) != null) throw AdminException("The user name $username is taken.")
            val id = InviteService.createUser(username, hash, now())
            AccessService.addGrants(null, id, null, setOf(Scope.ADMIN), now())
            audit(now(), client, null, "ctl", "users.create-owner", target = username)
        }
    }

    suspend fun resetPassword(username: String, password: String) {
        val hash = checkedHash(password, username)
        db.query {
            val id = find(username) ?: throw unknown(username)
            Users.update({ Users.id eq id }) {
                it[passwordHash] = hash
                it[updatedAt] = now()
            }
            signOutEverywhere(id)
            SftpCredentials.deleteWhere { userId eq id }
            audit(now(), client, null, "ctl", "users.password.reset", target = username)
        }
    }

    suspend fun resetTwoFactor(username: String) = db.query {
        val id = find(username) ?: throw unknown(username)
        AuthService.removeTwoFactor(id)
        signOutEverywhere(id)
        audit(now(), client, null, "ctl", "users.2fa.reset", target = username)
    }

    private fun signOutEverywhere(id: String) {
        Sessions.deleteWhere { userId eq id }
        LoginChallenges.deleteWhere { userId eq id }
    }

    private suspend fun checkedHash(password: String, username: String): String {
        passwordProblem(password, username)?.let { throw AdminException(it) }
        return hasher.hash(password)
    }

    private fun find(username: String) = Users.selectAll().where { Users.usernameNorm eq normalizeUsername(username) }.singleOrNull()?.get(Users.id)
    private fun unknown(username: String) = AdminException("There is no user called $username.")
}
