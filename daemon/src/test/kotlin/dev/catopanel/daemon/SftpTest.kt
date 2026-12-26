package dev.catopanel.daemon

import dev.catopanel.core.access.Scope
import dev.catopanel.core.files.FileRefusal
import dev.catopanel.host.sftp.SftpServer
import dev.catopanel.testkit.POLICY_TABLE
import io.ktor.client.statement.HttpResponse
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import org.apache.sshd.client.SshClient
import org.apache.sshd.client.auth.password.UserAuthPasswordFactory
import org.apache.sshd.client.keyverifier.AcceptAllServerKeyVerifier
import org.apache.sshd.client.session.ClientSession
import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.common.digest.BuiltinDigests
import org.apache.sshd.common.util.net.SshdSocketAddress
import org.apache.sshd.sftp.client.SftpClient
import org.apache.sshd.sftp.client.SftpClient.OpenMode
import org.apache.sshd.sftp.client.SftpClientFactory
import org.apache.sshd.sftp.common.SftpConstants
import org.apache.sshd.sftp.common.SftpException
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeText

private const val HALL = "hall00000001"
private const val FORGE = "forge0000001"
private const val CONFIG = "game/BepInEx/config"
private val FILES = arrayOf(Scope.SERVER_VIEW, Scope.SERVER_SFTP, Scope.SERVER_FILES_VIEW, Scope.SERVER_FILES_EDIT)

class SftpTest {
    @TempDir lateinit var dir: Path
    private lateinit var panel: TestPanel
    private val ssh = SshClient.setUpDefaultClient().apply { serverKeyVerifier = AcceptAllServerKeyVerifier.INSTANCE; userAuthFactories = listOf(UserAuthPasswordFactory.INSTANCE); start() }
    private val root get() = panel.paths.servers.resolve(HALL)

    @BeforeEach
    fun open() {
        panel = TestPanel(dir, sftp = SftpConfig(enabled = true, bind = "127.0.0.1", port = 0, publicHost = "panel.example.com", hostKeyFile = "${dir.resolve("host_key")}"))
        for (folder in listOf(CONFIG, "game/BepInEx/plugins", "save/worlds_local", "mods-disabled", "home")) root.resolve(folder).createDirectories()
        root.resolve("$CONFIG/a.cfg").writeText("old text")
        root.resolve("save/worlds_local/Midgard.db").writeText("world")
        root.resolve("home/secret").writeText("hidden")
    }

    @AfterEach
    fun close() {
        ssh.stop()
        panel.close()
    }

    private fun sftp(block: suspend TestPanel.() -> Unit) = panel.test {
        soon("SFTP is on") { services.sftp.port != null }
        server(HALL, "The hall")
        server(FORGE, "The forge")
        user("Owner", setOf(Scope.ADMIN))
        block()
    }
    private suspend fun soon(what: String, ms: Long = 5_000, ready: suspend () -> Boolean) {
        val end = System.nanoTime() + ms * 1_000_000
        while (!ready()) { check(System.nanoTime() < end) { "Not in time: $what" }; delay(20) }
    }
    private suspend fun TestPanel.someone(name: String, vararg scopes: Scope): Browser {
        user(name, servers = mapOf(HALL to scopes.toSet()))
        return signedIn(name)
    }
    private suspend fun Browser.newPassword(server: String = HALL): String = send("POST", "/servers/$server/sftp/password").json().text("password")

    private suspend fun Browser.member(id: String, vararg scopes: String) {
        val version = (send("GET", "/servers/$HALL/members").json().at("members") as JsonArray).first { it.text("userId") == id }.text("version")
        assertEquals("204 ", send("PUT", "/servers/$HALL/members/$id", """{"scopes":[${scopes.joinToString { "\"$it\"" }}]}""", mapOf("If-Match" to version)).code())
    }

    private fun connect(username: String, password: String): ClientSession {
        val session = ssh.connect(username, "127.0.0.1", checkNotNull(panel.services.sftp.port)).verify(Duration.ofSeconds(10)).session
        session.addPasswordIdentity(password)
        session.auth().verify(Duration.ofSeconds(10))
        return session
    }
    private fun refused(username: String, password: String) { assertThrows(Exception::class.java, { connect(username, password) }, username) }
    private fun files(session: ClientSession): SftpClient = SftpClientFactory.instance().createSftpClient(session)
    private suspend fun client(browser: Browser, name: String) = files(connect("$name.$HALL", browser.newPassword()))
    private fun SftpClient.put(path: String, content: ByteArray, vararg how: OpenMode = arrayOf(OpenMode.Write, OpenMode.Create, OpenMode.Truncate)) = write(path, how.toList()).use { it.write(content) }
    private fun SftpClient.names(path: String) = readDir(path).map { it.filename }.sorted()
    private fun status(block: () -> Unit): Pair<Int, String> = assertThrows(SftpException::class.java) { block() }.let { it.status to it.message.orEmpty() }
    private fun staged() = Files.list(panel.paths.staging).use { it.map { file -> file.name }.toList() }

    @Test
    fun `works like the file browser`() = sftp {
        val owner = signedIn("Owner")
        client(owner, "Owner").use { client ->
            assertEquals("/", client.canonicalPath("."))
            assertEquals(listOf("game", "mods-disabled", "save"), client.names("/"))
            assertEquals(listOf("a.cfg"), client.names("/$CONFIG"))
            assertTrue(client.stat("/game").isDirectory)
            assertEquals(8, client.stat("$CONFIG/a.cfg").size)
            assertEquals("old text", client.read("$CONFIG/a.cfg").use { it.readBytes() }.decodeToString())

            val large = ByteArray(3_000_000) { (it * 31 / 7).toByte() }
            client.put("$CONFIG/large.txt", large)
            assertArrayEquals(large, root.resolve("$CONFIG/large.txt").readBytes())
            assertArrayEquals(large, client.read("$CONFIG/large.txt").use { it.readBytes() })
            // What apps do after an upload, and what they expect to work.
            client.setStat("$CONFIG/large.txt", SftpClient.Attributes().perms(0x1FF).modifyTime(1))

            client.mkdir("$CONFIG/sub")
            client.rename("$CONFIG/large.txt", "$CONFIG/sub/moved.txt")
            assertEquals(SftpConstants.SSH_FX_FAILURE, status { client.rmdir("$CONFIG/sub") }.first)
            assertTrue(root.resolve("$CONFIG/sub/moved.txt").exists())
            assertEquals(SftpConstants.SSH_FX_FAILURE, status { client.remove("$CONFIG/sub") }.first)
            client.remove("$CONFIG/sub/moved.txt")
            client.rmdir("$CONFIG/sub")
            assertFalse(root.resolve("$CONFIG/sub").exists())
            // A rename never replaces.
            client.put("$CONFIG/b.cfg", "b".toByteArray())
            assertEquals(SftpConstants.SSH_FX_FAILURE, status { client.rename("$CONFIG/b.cfg", "$CONFIG/a.cfg") }.first)
            assertEquals("old text", root.resolve("$CONFIG/a.cfg").readText())
        }
        assertEquals(emptyList<String>(), staged())
        val events = audit()
        for (event in listOf("sftp.password.create OK Owner", "sftp.login OK Owner", "files.upload OK Owner $CONFIG/large.txt", "files.move OK Owner $CONFIG/large.txt", "files.delete OK Owner $CONFIG/sub", "files.download OK Owner $CONFIG/a.cfg")) assertTrue(event in events, event)
        assertTrue("SFTP" in auditText())
    }

    @Test
    fun `nothing outside the three folders can be reached, and links cannot be made`() = sftp {
        client(signedIn("Owner"), "Owner").use { client ->
            for (path in listOf("home/secret", "/../../home/secret", "game/../home/secret", "game/../../$FORGE", "/etc/passwd", ".lock")) {
                assertEquals(SftpConstants.SSH_FX_NO_SUCH_FILE, status { client.stat(path) }.first, path)
                assertEquals(SftpConstants.SSH_FX_NO_SUCH_FILE, status { client.read(path).use { check(it.read() < 0) } }.first, path)
                assertEquals(SftpConstants.SSH_FX_NO_SUCH_FILE, status { client.put(path, "x".toByteArray()) }.first, path)
            }
            assertEquals(SftpConstants.SSH_FX_OP_UNSUPPORTED, status { client.symLink("$CONFIG/link", "/etc/passwd") }.first)
            assertThrows(Exception::class.java) { client.link("$CONFIG/link", "$CONFIG/a.cfg", false) }
            for (path in listOf("", "game", "save")) assertThrows(SftpException::class.java, { client.rmdir("/$path") }, path)
        }
    }

    @Test
    fun `is for files only`() = sftp {
        val session = connect("Owner.$HALL", signedIn("Owner").newPassword())
        for (channel in listOf(session.createExecChannel("id"), session.createExecChannel("scp -t /"), session.createShellChannel(), session.createSubsystemChannel("shell"))) {
            assertThrows(Exception::class.java) { channel.open().verify(Duration.ofSeconds(5)); check(channel.exitStatus == 0) }
        }
        assertThrows(Exception::class.java) { session.createDirectTcpipChannel(SshdSocketAddress("127.0.0.1", 0), SshdSocketAddress("127.0.0.1", 22)).open().verify(Duration.ofSeconds(5)) }
        assertThrows(Exception::class.java) { session.startRemotePortForwarding(SshdSocketAddress("127.0.0.1", 0), SshdSocketAddress("127.0.0.1", 22)) }
        // And that did not end what is allowed.
        assertEquals(3, files(session).names("/").size)
    }

    @Test
    fun `takes only its own password, only for its own server`() = sftp {
        val owner = signedIn("Owner")
        refused("Owner.$HALL", PASSWORD)
        val password = owner.newPassword()
        assertEquals(32, password.length)
        refused("Owner.$HALL", PASSWORD)
        refused("Owner.$FORGE", password)
        refused("Owner", password)
        refused("nobody.$HALL", password)
        connect("OWNER.$HALL", password).close()
        assertEquals(401, owner.login("Owner", password).status.value)
        val stored = auditText() + panel.db.file()
        assertFalse(password in stored)

        val again = owner.newPassword()
        assertNotEquals(password, again)
        refused("Owner.$HALL", password)
        connect("Owner.$HALL", again).close()
        // Names may have dots.
        val dots = someone("bjorn.the.bear", *FILES)
        connect("bjorn.the.bear.$HALL", dots.newPassword()).close()
    }
    private fun dev.catopanel.daemon.db.PanelDatabase.file() = Files.list(dir).use { all -> all.filter { it.name.startsWith("api.db") }.map { it.readBytes().decodeToString() }.toList().joinToString() }

    @Test
    fun `shows how to connect, and the password only once`() = sftp {
        val someone = someone("astrid", Scope.SERVER_VIEW, Scope.SERVER_SFTP)
        val before = someone.send("GET", "/servers/$HALL/sftp").json()
        assertEquals(emptyList<String>(), OpenApi.errors("SftpDetails", before.toString()))
        assertNull(before.at("passwordCreatedAt"))
        assertEquals(listOf("true", "panel.example.com", "astrid.$HALL"), listOf(before.text("available"), before.text("host"), before.text("username")))
        val key = KeyUtils.getFingerPrint(BuiltinDigests.sha256, SftpServer.hostKey(dir.resolve("host_key")).public)
        assertEquals(key, before.text("fingerprint"))
        val made: HttpResponse = someone.send("POST", "/servers/$HALL/sftp/password")
        assertEquals("no-store", made.headers["Cache-Control"])
        val password = made.json().text("password")
        connect("astrid.$HALL", password).close()
        val after = someone.send("GET", "/servers/$HALL/sftp").json()
        assertEquals(emptyList<String>(), OpenApi.errors("SftpDetails", after.toString()))
        assertTrue(after.at("passwordCreatedAt") != null && after.at("lastUsedAt") != null)
        assertFalse(password in after.toString())
        assertEquals("204 ", someone.send("DELETE", "/servers/$HALL/sftp/password").code())
        refused("astrid.$HALL", password)

        val without = someone("reader", Scope.SERVER_VIEW, Scope.SERVER_FILES_VIEW)
        assertEquals("403 FORBIDDEN", without.send("GET", "/servers/$HALL/sftp").code())
        assertEquals("403 FORBIDDEN", without.send("POST", "/servers/$HALL/sftp/password").code())
        now += 60 * 60_000
        assertEquals("403 RECENT_SIGN_IN_REQUIRED", someone.send("POST", "/servers/$HALL/sftp/password").code())
    }

    /** The same answers as the browser and as the policy itself. */
    @Test
    fun `FilePolicy decides the same here and in the browser`() = sftp {
        val owner = signedIn("Owner")
        val people = listOf(someone("filer", *FILES) to "filer", someone("modder", *FILES, Scope.SERVER_MODS_MANAGE) to "modder")
        val clients = people.map { (browser, name) -> client(browser, name) }
        for (path in POLICY_TABLE.keys) if (POLICY_TABLE.getValue(path).any { it != FileRefusal.HIDDEN }) root.resolve(path).parent.createDirectories()

        suspend fun compare(column: Int) {
            for ((path, expected) in POLICY_TABLE) for ((at, person) in people.withIndex()) {
                val (browser, name) = person
                val want = expected[at * 2 + column]
                val target = root.resolve(path)
                val gone = !target.exists()
                val inBrowser = when (browser.send("POST", "/servers/$HALL/files/upload?path=$path", "text".toByteArray()).code()) {
                    "404 NOT_FOUND" -> FileRefusal.HIDDEN
                    "403 FORBIDDEN" -> FileRefusal.NOT_ALLOWED
                    "403 NEEDS_MODS" -> FileRefusal.NEEDS_MODS
                    "409 FIXED_FOLDER" -> FileRefusal.FIXED
                    "409 SERVER_RUNNING" -> FileRefusal.STOP_FIRST
                    else -> null
                }
                if (gone && target.isRegularFile()) target.deleteIfExists()
                assertEquals(want, inBrowser, "browser, $name, $path")
                val overSftp = try {
                    clients[at].put(path, "text".toByteArray(), OpenMode.Write, OpenMode.Create, OpenMode.Exclusive)
                    null
                } catch (e: SftpException) {
                    when {
                        e.status == SftpConstants.SSH_FX_NO_SUCH_FILE -> FileRefusal.HIDDEN
                        FileRefusal.NEEDS_MODS.message in e.message.orEmpty() -> FileRefusal.NEEDS_MODS
                        e.status == SftpConstants.SSH_FX_PERMISSION_DENIED -> FileRefusal.NOT_ALLOWED
                        else -> FileRefusal.entries.firstOrNull { it.message in e.message.orEmpty() }
                    }
                }
                if (gone && target.isRegularFile()) target.deleteIfExists()
                assertEquals(want, overSftp, "SFTP, $name, $path")
            }
        }
        compare(1)
        owner.send("POST", "/servers/$HALL/actions/start")
        finished(HALL)
        compare(0)
        assertEquals(emptyList<String>(), staged())
    }

    @Test
    fun `code cannot be brought in by another name`() = sftp {
        val client = client(someone("filer", *FILES), "filer")
        client.put("$CONFIG/a.txt", "text".toByteArray())
        for (attempt in listOf<() -> Unit>(
            { client.put("game/BepInEx/plugins/a.dll", "x".toByteArray()) },
            { client.put("$CONFIG/program.txt", "MZ code".toByteArray()) },
            { client.put("$CONFIG/program.txt.filepart", "MZ code".toByteArray()) },
            { client.rename("$CONFIG/a.txt", "$CONFIG/a.dll") },
            { client.rename("$CONFIG/a.txt", "game/BepInEx/plugins/a.txt") },
        )) assertEquals(SftpConstants.SSH_FX_PERMISSION_DENIED, status(attempt).first)
        assertEquals(listOf("a.cfg", "a.txt"), client.names(CONFIG))
        assertEquals(emptyList<String>(), staged())
        assertEquals(5, audit().count { " DENIED filer" in it }, audit().joinToString("\n"))
    }

    @Test
    fun `a lost connection leaves the old file, and an upload can go on`() = sftp {
        val owner = signedIn("Owner")
        val password = owner.newPassword()
        fun halfway(path: String, vararg how: OpenMode) {
            val session = connect("Owner.$HALL", password)
            val client = files(session)
            val handle = client.open(path, how.toList())
            client.write(handle, 0, "half of ".toByteArray(), 0, 8)
            assertEquals(1, staged().size)
            session.close(true)
        }
        halfway("$CONFIG/a.cfg", OpenMode.Write, OpenMode.Create, OpenMode.Truncate)
        soon("the temporary file is gone") { staged().isEmpty() }
        assertEquals("old text", root.resolve("$CONFIG/a.cfg").readText())

        // WinSCP and others: under a temporary name, continued later, then renamed.
        halfway("$CONFIG/new.cfg.filepart", OpenMode.Write, OpenMode.Create, OpenMode.Truncate)
        soon("the part is kept") { staged().isEmpty() && root.resolve("$CONFIG/new.cfg.filepart").exists() }
        val client = files(connect("Owner.$HALL", password))
        val size = client.stat("$CONFIG/new.cfg.filepart").size
        assertEquals(8, size)
        client.open("$CONFIG/new.cfg.filepart", OpenMode.Write).use { client.write(it, size, "the text".toByteArray(), 0, 8) }
        client.rename("$CONFIG/new.cfg.filepart", "$CONFIG/new.cfg")
        assertEquals("half of the text", root.resolve("$CONFIG/new.cfg").readText())

        // OpenSSH and FileZilla: into the file itself, after what is there.
        client.open("$CONFIG/a.cfg", OpenMode.Write, OpenMode.Append).use { client.write(it, 0, " and new".toByteArray(), 0, 8) }
        assertEquals("old text and new", root.resolve("$CONFIG/a.cfg").readText())
    }

    /** What FileZilla does when a connection breaks: it asks how much is there, and goes on after that. */
    @Test
    fun `a large upload goes on over a new connection`() = sftp {
        val owner = signedIn("Owner")
        val password = owner.newPassword()
        val path = "game/BepInEx/plugins/Large.dll"
        val content = ByteArray(5_000_000) { (it * 31 / 7).toByte() }.also { it[0] = 'M'.code.toByte(); it[1] = 'Z'.code.toByte() }
        fun SftpClient.some(handle: SftpClient.Handle, from: Int, to: Int) { for (at in from until to step 30_000) write(handle, at.toLong(), content, at, minOf(30_000, to - at)) }
        root.resolve(path).writeText("MZ old")

        // The connection ends, and we are told.
        val first = connect("Owner.$HALL", password)
        files(first).let { it.some(it.open(path, OpenMode.Write, OpenMode.Create, OpenMode.Truncate), 0, 2_100_000) }
        first.close(true)
        val client = files(connect("Owner.$HALL", password))
        soon("the part shows") { client.stat(path).size == 2_100_000L }
        assertEquals(2_100_000L, client.readDir("game/BepInEx/plugins").single { it.filename == "Large.dll" }.attributes.size)
        assertEquals("MZ old", root.resolve(path).readText(), "the game still has the old one")

        // The connection goes silent. Nobody tells us, and it still looks open.
        val silent = client.open(path, OpenMode.Write)
        client.some(silent, 2_100_000, 3_900_000)
        val third = files(connect("Owner.$HALL", password))
        assertEquals(6L, third.stat(path).size, "one that is running is not touched")
        now += 11_000
        assertEquals(3_900_000L, third.stat(path).size)
        val last = third.open(path, OpenMode.Write)
        assertTrue("another connection" in status { client.write(silent, 0, content, 0, 10) }.second)
        third.some(last, 3_900_000, content.size)
        third.close(last)
        assertArrayEquals(content, root.resolve(path).readBytes())
        assertEquals(emptyList<String>(), staged())
        assertEquals(content.size.toLong(), third.stat(path).size)
    }

    @Test
    fun `a part that is left alone goes away, and nobody else sees it`() = sftp {
        val owner = signedIn("Owner")
        val password = owner.newPassword()
        val path = "game/BepInEx/plugins/Large.dll"
        fun leave() = connect("Owner.$HALL", password).let { session ->
            files(session).let { it.write(it.open(path, OpenMode.Write, OpenMode.Create), 0, ByteArray(30_000), 0, 30_000); it.write(it.open(path, OpenMode.Write, OpenMode.Create), 1_500_000, ByteArray(30_000), 0, 30_000) }
            session.close(true)
        }
        leave()
        val client = files(connect("Owner.$HALL", password))
        soon("the part shows") { runCatching { client.stat(path).size }.getOrNull() == 1_530_000L }
        soon("only that one is kept") { staged().size == 1 }
        val other = client(someone("viking", *FILES), "viking")
        assertEquals(SftpConstants.SSH_FX_NO_SUCH_FILE, status { other.stat(path) }.first)
        client.remove(path)
        assertEquals(emptyList<String>(), staged())
        leave()
        soon("it is kept again") { staged().size == 1 && runCatching { client.stat(path) }.isSuccess }
        now += 61 * 60_000
        services.sftp.dropExpired()
        assertEquals(emptyList<String>(), staged())
    }

    @Test
    fun `losing access ends the connection`() = sftp {
        val owner = signedIn("Owner")
        val ways: List<Pair<String, suspend (String, Browser) -> Unit>> = listOf(
            "permission removed" to { id, _ -> owner.member(id, "server.view", "server.files.view") },
            "account disabled" to { id, _ -> assertEquals("204 ", owner.send("PATCH", "/users/$id", """{"disabled":true}""").code()) },
            "password replaced" to { _, own -> own.newPassword() },
            "password removed" to { _, own -> own.send("DELETE", "/servers/$HALL/sftp/password") },
            "account password changed" to { _, own -> assertEquals("204 ", own.send("POST", "/auth/password", """{"currentPassword":"$PASSWORD","newPassword":"nine loud ravens today"}""").code()) },
        )
        for ((number, way) in ways.withIndex()) {
            val name = "viking$number"
            val id = user(name, servers = mapOf(HALL to FILES.toSet()))
            val own = signedIn(name)
            val password = own.newPassword()
            val session = connect("$name.$HALL", password)
            val client = files(session)
            val upload = client.open("$CONFIG/half$number.cfg.part", OpenMode.Write, OpenMode.Create)
            client.write(upload, 0, "half".toByteArray(), 0, 4)
            now += 61_000
            way.second(id, own)
            assertThrows(Exception::class.java, { check(client.names("/game").isEmpty()) }, way.first)
            soon("closed after: ${way.first}") { !session.isOpen }
            refused("$name.$HALL", password)
            soon("cleaned up after: ${way.first}") { staged().isEmpty() }
            assertFalse(root.resolve("$CONFIG/half$number.cfg.part").exists(), way.first)
        }
    }

    @Test
    fun `a password does not come back with the permission`() = sftp {
        val owner = signedIn("Owner")
        val id = user("viking", servers = mapOf(HALL to FILES.toSet()))
        val password = signedIn("viking").newPassword()
        owner.member(id, "server.view")
        owner.member(id, "server.view", "server.sftp")
        refused("viking.$HALL", password)
    }

    @Test
    fun `guessing is limited and written down`() = sftp {
        val password = signedIn("Owner").newPassword()
        repeat(10) { refused("Owner.$HALL", "guess $it") }
        refused("Owner.$HALL", password)
        assertEquals(10, audit().count { it.startsWith("sftp.login FAILED Owner") })
        assertFalse("guess" in auditText())
        // The account is not locked, only this address, and not forever.
        now += 11 * 60_000
        repeat(12) { connect("Owner.$HALL", password).close() }
    }

    @Test
    fun `ten connections each`() = sftp {
        val password = signedIn("Owner").newPassword()
        val open = List(10) { connect("Owner.$HALL", password) }
        refused("Owner.$HALL", password)
        assertTrue(open.all { it.isOpen })
        open.first().close()
        soon("there is room") { try { connect("Owner.$HALL", password); true } catch (_: Exception) { false } }
    }

    @Test
    fun `the host key stays the same`() {
        val file = dir.resolve("key")
        val made = SftpServer.hostKey(file)
        assertEquals(made.public, SftpServer.hostKey(file).public)
        if ("posix" in file.fileSystem.supportedFileAttributeViews()) assertEquals("[OWNER_READ, OWNER_WRITE]", Files.getPosixFilePermissions(file).sorted().toString())
    }

    @Test
    fun `can be turned off`() = runBlocking {
        panel.close()
        panel = TestPanel(dir.resolve("other").createDirectories())
        panel.test {
            server(HALL)
            user("Owner", setOf(Scope.ADMIN))
            val owner = signedIn("Owner")
            assertEquals("false", owner.send("GET", "/servers/$HALL/sftp").json().text("available"))
            assertEquals("409 SFTP_OFF", owner.send("POST", "/servers/$HALL/sftp/password").code())
        }
    }
}
