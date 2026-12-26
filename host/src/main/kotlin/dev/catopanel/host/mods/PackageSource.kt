package dev.catopanel.host.mods

import dev.catopanel.core.mods.ModRef
import dev.catopanel.core.mods.ModSite
import dev.catopanel.core.mods.ModVersion
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/** @property forValheim whether its author listed it for this game */
data class PackageVersion(
    val namespace: String,
    val name: String,
    val version: String,
    val downloadUrl: String,
    val requires: List<ModRef> = emptyList(),
    val categories: List<String> = emptyList(),
    val deprecated: Boolean = false,
    val forValheim: Boolean = true,
    val site: ModSite = ModSite.THUNDERSTORE,
)

/** The message can be shown to users. */
open class ModProblem(message: String) : Exception(message)
class NoSuchPackage(message: String) : ModProblem(message)
/** The owner does not want this site to be asked. */
class SiteOff(site: ModSite) : ModProblem("${site.title} is turned off in this panel's configuration.")
/** Only this mod is affected. The site itself works. */
class OddVersion(message: String) : ModProblem(message)

interface PackageSource {
    fun newest(namespace: String, name: String): PackageVersion

    /** One exact version. */
    fun version(namespace: String, name: String, version: String): PackageVersion

    /** Writes the archive to [target], which must be out of the game's reach. */
    fun download(version: PackageVersion, target: Path, maxBytes: Long)
}

class Thunderstore(
    base: String = "https://thunderstore.io",
    allowed: Set<String> = setOf("https://thunderstore.io", "https://ccdn.thunderstore.io"),
    now: () -> Long = System::currentTimeMillis,
) : PackageApi(ModSite.THUNDERSTORE, base, allowed, now)

/** Answers like Thunderstore, on purpose, so that mod managers can use both. */
class Hexium(
    base: String = "https://hexium.gg",
    allowed: Set<String> = setOf("https://hexium.gg", "https://cdn.hexium.gg"),
    now: () -> Long = System::currentTimeMillis,
) : PackageApi(ModSite.HEXIUM, base, allowed, now)

/** The API is marked experimental, so nothing outside this class may depend on its shape. */
sealed class PackageApi(private val site: ModSite, private val base: String, allowed: Set<String>, private val now: () -> Long) : PackageSource {
    private val malformed = "${site.title}'s answer could not be understood."
    private val origins = allowed.map(URI::create).map(::origin).toSet()
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build()
    private val cache = object : LinkedHashMap<String, Pair<Long, PackageVersion>>() {
        override fun removeEldestEntry(eldest: Map.Entry<String, Pair<Long, PackageVersion>>) = size > MAX_CACHED
    }

    @Serializable private class Package(
        val latest: Version,
        @SerialName("is_deprecated") val deprecated: Boolean = false,
        @SerialName("community_listings") val listings: List<Listing> = emptyList(),
    )
    @Serializable private class Listing(val community: String, val categories: List<String> = emptyList())
    @Serializable private class Version(
        val namespace: String,
        val name: String,
        @SerialName("version_number") val version: String,
        @SerialName("download_url") val url: String,
        val dependencies: List<String> = emptyList(),
    )

    override fun newest(namespace: String, name: String): PackageVersion = cached("$namespace/$name") {
        val answer = ask<Package>(namespace, name, "")
        val listing = answer.listings.firstOrNull { it.community == "valheim" }
        read(answer.latest, namespace, name).copy(
            categories = listing?.categories.orEmpty(), deprecated = answer.deprecated, forValheim = listing != null,
        )
    }

    override fun version(namespace: String, name: String, version: String): PackageVersion = cached("$namespace/$name/$version") {
        require(ModVersion.parse(version) != null) { "Not a version" }
        // Only the package itself has the categories.
        val newest = newest(namespace, name)
        if (newest.version == version) return@cached newest
        val found = read(ask<Version>(namespace, name, "$version/"), namespace, name)
        if (found.version != version) throw ModProblem(malformed)
        newest.copy(version = version, downloadUrl = found.downloadUrl, requires = found.requires)
    }

    private fun cached(key: String, ask: () -> PackageVersion): PackageVersion {
        synchronized(cache) { cache[key] }?.let { (at, version) -> if (now() - at < CACHE_MS) return version }
        return ask().also { synchronized(cache) { cache.remove(key); cache[key] = now() to it } }
    }

    private inline fun <reified T> ask(namespace: String, name: String, rest: String): T {
        require(ModRef.isAuthor(namespace) && ModRef.isName(name)) { "Not a package name" }
        val text = get(URI("$base/api/experimental/package/$namespace/$name/$rest")) { it.readNBytes(MAX_ANSWER + 1) }
        if (text.size > MAX_ANSWER) throw ModProblem(malformed)
        return try {
            JSON.decodeFromString<T>(text.decodeToString())
        } catch (_: SerializationException) {
            throw ModProblem(malformed)
        }
    }

    private fun read(answer: Version, namespace: String, name: String): PackageVersion {
        if (answer.namespace != namespace || answer.name != name) throw ModProblem(malformed)
        if (ModVersion.parse(answer.version) == null) throw oddVersion("$name ${answer.version}")
        val requires = answer.dependencies.map { text -> ModRef.parse(text)?.takeIf { it.version != null } ?: throw oddVersion("$name needs $text, which") }
        return PackageVersion(namespace, name, answer.version, answer.url, requires, site = site)
    }

    /** Test versions, such as 0.1.0-beta.2. What the site sent is shown, so it is kept short and plain. */
    private fun oddVersion(what: String) = OddVersion("${what.filter { it.isLetterOrDigit() || it in " ._-+," }.take(200)} has a version number the panel cannot compare. It handles versions like 1.2.3, not test versions.")

    override fun download(version: PackageVersion, target: Path, maxBytes: Long) {
        val uri = runCatching { URI(version.downloadUrl) }.getOrNull() ?: throw ModProblem(malformed)
        get(uri) { body ->
            Files.newOutputStream(target).use { out ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val read = body.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > maxBytes) throw ModProblem("The download is larger than ${maxBytes / (1024 * 1024)} MB.")
                    out.write(buffer, 0, read)
                }
            }
        }
    }

    /** Checks every address before asking it, also after a redirect. */
    private fun <T> get(start: URI, read: (InputStream) -> T): T {
        var uri = start
        repeat(4) {
            if (uri.host == null || uri.rawUserInfo != null || origin(uri) !in origins) throw ModProblem("${site.title} sent the panel to an address it does not trust.")
            val response = try {
                client.send(HttpRequest.newBuilder(uri).timeout(Duration.ofMinutes(5)).build(), HttpResponse.BodyHandlers.ofInputStream())
            } catch (e: IOException) {
                throw ModProblem("${site.title} could not be reached.").apply { initCause(e) }
            }
            response.body().use { body ->
                if (response.statusCode() == 200) return try {
                    read(body)
                } catch (e: IOException) {
                    throw ModProblem("The download from ${site.title} broke off.").apply { initCause(e) }
                }
            }
            if (response.statusCode() == 404) throw NoSuchPackage("${site.title} has no such mod or version. Check the name, capital letters too.")
            if (response.statusCode() !in 300..399) throw ModProblem("${site.title} answered with error ${response.statusCode()}.")
            uri = response.headers().firstValue("location").map { runCatching { uri.resolve(it) }.getOrNull() }.orElse(null) ?: throw ModProblem(malformed)
        }
        throw ModProblem("${site.title} redirected too often.")
    }

    private fun origin(uri: URI) = "${uri.scheme}://${uri.host}:${uri.port}"

    private companion object {
        const val CACHE_MS = 10 * 60_000L
        const val MAX_ANSWER = 1024 * 1024
        const val MAX_CACHED = 500
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
