package dev.catopanel.host.sftp

import org.apache.sshd.common.AttributeRepository
import org.apache.sshd.common.SshConstants
import org.apache.sshd.common.compression.BuiltinCompressions
import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.common.config.keys.writer.openssh.OpenSSHKeyPairResourceWriter
import org.apache.sshd.common.digest.BuiltinDigests
import org.apache.sshd.common.global.KeepAliveHandler
import org.apache.sshd.common.keyprovider.KeyPairProvider
import org.apache.sshd.common.session.Session
import org.apache.sshd.common.session.SessionListener
import org.apache.sshd.common.signature.BuiltinSignatures
import org.apache.sshd.common.util.io.resource.PathResource
import org.apache.sshd.common.util.security.SecurityUtils
import org.apache.sshd.core.CoreModuleProperties
import org.apache.sshd.server.Environment
import org.apache.sshd.server.ExitCallback
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.auth.password.UserAuthPasswordFactory
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.channel.ChannelSessionFactory
import org.apache.sshd.server.command.Command
import org.apache.sshd.server.forward.RejectAllForwardingFilter
import org.apache.sshd.server.session.ServerSession
import org.apache.sshd.server.subsystem.SubsystemFactory
import org.slf4j.LoggerFactory
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.attribute.PosixFilePermissions
import java.security.KeyPair
import java.security.spec.ECGenParameterSpec
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * One FileZilla uses up to 4 connections, and after a hiccup the dead ones count for a while.
 *
 * @property checkMs how often it is checked that people are still allowed in; within 5 s is promised
 */
data class SftpLimits(val perOwner: Int = 10, val signedIn: Int = 40, val connections: Int = 80, val perAddress: Int = 24, val checkMs: Long = 3_000)

/**
 * SSH with a password and the `sftp` subsystem, and nothing else: what is not listed here is not there. This port
 * faces the internet, so every limit counts before someone has signed in, too.
 */
class SftpServer(bind: String, port: Int, private val hostKey: KeyPair, private val gate: SftpGate, private val limits: SftpLimits = SftpLimits()) : AutoCloseable {
    private class SignedIn(val account: SftpAccount) { @Volatile var lastUsed = System.nanoTime() }

    private val signedIn = ConcurrentHashMap<Session, SignedIn>()
    private val watch = Executors.newSingleThreadScheduledExecutor { Thread(it, "sftp-watch").apply { isDaemon = true } }
    private val server: SshServer = SshServer.setUpDefaultServer()

    /** The one in use, also when it was asked for any free one. */
    val port: Int get() = server.port

    init {
        with(server) {
            host = bind
            this.port = port
            keyPairProvider = KeyPairProvider.wrap(hostKey)
            userAuthFactories = listOf(UserAuthPasswordFactory.INSTANCE)
            setPasswordAuthenticator { username, password, session -> signIn(session, username, password) }
            publickeyAuthenticator = null
            keyboardInteractiveAuthenticator = null
            hostBasedAuthenticator = null

            subsystemFactories = listOf(object : SubsystemFactory {
                override fun getName() = "sftp"
                override fun createSubsystem(channel: ChannelSession): Command = Sftp(channel.session)
            })
            shellFactory = null
            commandFactory = null
            channelFactories = listOf(ChannelSessionFactory.INSTANCE)
            globalRequestHandlers = listOf(KeepAliveHandler.INSTANCE)
            forwardingFilter = RejectAllForwardingFilter.INSTANCE
            agentFactory = null

            // Compressed data can be made to grow a thousandfold.
            compressionFactories = listOf(BuiltinCompressions.none)
            signatureFactories = listOf(BuiltinSignatures.nistp256)
            macFactories = macFactories.filterNot { "sha1" in it.name }

            CoreModuleProperties.SERVER_IDENTIFICATION.set(this, "CatoPanel")
            CoreModuleProperties.AUTH_TIMEOUT.set(this, Duration.ofSeconds(30))
            CoreModuleProperties.IDLE_TIMEOUT.set(this, Duration.ofMinutes(10))
            CoreModuleProperties.MAX_AUTH_REQUESTS.set(this, 4)
            CoreModuleProperties.MAX_CONCURRENT_CHANNELS.set(this, 4)
            addSessionListener(object : SessionListener {
                override fun sessionCreated(session: Session) {
                    val open = activeSessions
                    if (open.size > limits.connections || open.count { address(it) == address(session) } > limits.perAddress) session.close(true)
                }
                override fun sessionClosed(session: Session) { signedIn -= session }
            })
        }
    }

    /** What people compare the first time they connect. */
    val fingerprint: String = KeyUtils.getFingerPrint(BuiltinDigests.sha256, hostKey.public)

    /** @throws IOException if the port is taken */
    fun start() {
        server.start()
        watch.scheduleWithFixedDelay(::check, limits.checkMs, limits.checkMs, TimeUnit.MILLISECONDS)
    }

    /** Ends the connections of everyone who is not allowed in any more. Also call it after a change, to be faster. */
    fun check() {
        for ((session, who) in signedIn) try {
            if (!who.account.allowed()) session.close(true)
        } catch (e: Exception) {
            // One failed look, for example at a busy database, is not a reason to end an upload.
            log.warn("It could not be checked whether an SFTP connection is still allowed", e)
        }
    }

    override fun close() {
        watch.shutdownNow()
        server.stop(true)
    }

    private fun address(session: Session): String = (session.remoteAddress as? InetSocketAddress)?.address?.hostAddress.orEmpty().substringBefore('%')

    private fun signIn(session: ServerSession, username: String, password: String): Boolean {
        val connection = session.getAttribute(CONNECTION) ?: UUID.randomUUID().toString().also { session.setAttribute(CONNECTION, it) }
        val account = try {
            gate.signIn(address(session), connection, username, password)
        } catch (e: Exception) {
            log.error("An SFTP sign-in could not be checked", e)
            null
        } ?: return false
        synchronized(signedIn) {
            val own = signedIn.filterValues { it.account.owner == account.owner }
            if (own.size >= limits.perOwner) {
                // Often the rest of a lost connection, which nobody told us about.
                val unused = own.minBy { it.value.lastUsed }.takeIf { System.nanoTime() - it.value.lastUsed > UNUSED_NANOS }
                if (unused == null) return full(session, "You have ${limits.perOwner} SFTP connections open already.")
                signedIn -= unused.key
                unused.key.close(true)
            }
            if (signedIn.size >= limits.signedIn) return full(session, "Too many people are connected. Try again later.")
            signedIn[session] = SignedIn(account)
        }
        // It may have been closed while the password was checked, and then nobody will remove it.
        if (!session.isOpen) signedIn -= session
        return true
    }

    private fun full(session: ServerSession, message: String): Boolean {
        session.disconnect(SshConstants.SSH2_DISCONNECT_TOO_MANY_CONNECTIONS, message)
        return false
    }

    private inner class Sftp(private val session: ServerSession) : Command {
        private lateinit var input: InputStream
        private lateinit var output: OutputStream
        private lateinit var exit: ExitCallback

        override fun setInputStream(value: InputStream) { input = value }
        override fun setOutputStream(value: OutputStream) { output = value }
        override fun setErrorStream(value: OutputStream) {}
        override fun setExitCallback(value: ExitCallback) { exit = value }

        override fun start(channel: ChannelSession, env: Environment) {
            val who = signedIn[session] ?: throw IOException("Not signed in")
            thread(name = "sftp", isDaemon = true) {
                try {
                    SftpProtocol(who.account, Noticed(input) { who.lastUsed = System.nanoTime() }, output).run()
                } catch (e: IOException) {
                    log.debug("An SFTP connection ended: {}", e.message)
                } catch (e: Exception) {
                    log.error("An SFTP connection failed", e)
                } finally {
                    exit.onExit(0)
                }
            }
        }

        // The streams are closed before this, and that ends the thread. Interrupting it could break a file halfway in.
        override fun destroy(channel: ChannelSession) {}
    }

    private class Noticed(private val from: InputStream, private val used: () -> Unit) : InputStream() {
        override fun read(): Int = from.read().also { used() }
        override fun read(bytes: ByteArray, offset: Int, size: Int): Int = from.read(bytes, offset, size).also { used() }
        override fun available(): Int = from.available()
    }

    companion object {
        private val log = LoggerFactory.getLogger(SftpServer::class.java)
        private val CONNECTION = AttributeRepository.AttributeKey<String>()
        private const val UNUSED_NANOS = 30_000_000_000L

        /** Made once and then kept, because people's apps warn loudly when it changes. */
        fun hostKey(file: Path): KeyPair {
            if (Files.exists(file)) return Files.newInputStream(file).use { SecurityUtils.loadKeyPairIdentities(null, PathResource(file), it, null) }.first()
            val key = SecurityUtils.getKeyPairGenerator(KeyUtils.EC_ALGORITHM).run { initialize(ECGenParameterSpec("secp256r1")); generateKeyPair() }
            val fresh = file.resolveSibling("${file.fileName}.new")
            Files.deleteIfExists(fresh)
            if ("posix" in fresh.fileSystem.supportedFileAttributeViews()) Files.createFile(fresh, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
            Files.newOutputStream(fresh).use { OpenSSHKeyPairResourceWriter.INSTANCE.writePrivateKey(key, "CatoPanel", null, it) }
            Files.move(fresh, file, ATOMIC_MOVE)
            return key
        }
    }
}
