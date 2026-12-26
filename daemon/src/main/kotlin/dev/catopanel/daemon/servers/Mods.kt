package dev.catopanel.daemon.servers

import dev.catopanel.core.launch.BepInExState
import dev.catopanel.core.launch.Runner
import dev.catopanel.core.mods.ClientLabel
import dev.catopanel.core.mods.HeldMod
import dev.catopanel.core.mods.ModLimits
import dev.catopanel.core.mods.ModRef
import dev.catopanel.core.mods.ModSite
import dev.catopanel.core.mods.ModStep
import dev.catopanel.core.mods.ModVersion
import dev.catopanel.core.mods.OfferedMod
import dev.catopanel.core.mods.StepKind
import dev.catopanel.core.mods.modProblems
import dev.catopanel.core.mods.resolveMods
import dev.catopanel.daemon.db.ModDependencies
import dev.catopanel.daemon.db.ModFiles
import dev.catopanel.daemon.db.Mods
import dev.catopanel.daemon.db.PanelDatabase
import dev.catopanel.daemon.http.ProblemException
import dev.catopanel.daemon.security.Clock
import dev.catopanel.daemon.security.RateLimiter
import dev.catopanel.daemon.security.sha256Hex
import dev.catopanel.daemon.service.Actor
import dev.catopanel.daemon.service.AuditOutcome
import dev.catopanel.daemon.service.audit
import dev.catopanel.daemon.service.conflict
import dev.catopanel.daemon.service.invalid
import dev.catopanel.daemon.service.liveServer
import dev.catopanel.daemon.service.notFound
import dev.catopanel.daemon.service.tooMany
import dev.catopanel.host.fs.ChangedOnDisk
import dev.catopanel.host.fs.FileRefused
import dev.catopanel.host.fs.ServerFiles
import dev.catopanel.host.fs.deleteTree
import dev.catopanel.host.mods.ModArchive
import dev.catopanel.host.mods.ModPlaces
import dev.catopanel.host.mods.ModProblem
import dev.catopanel.host.mods.Move
import dev.catopanel.host.mods.NoSuchPackage
import dev.catopanel.host.mods.OddVersion
import dev.catopanel.host.mods.PackInstaller
import dev.catopanel.host.mods.PackageVersion
import dev.catopanel.host.mods.PlacedFile
import dev.catopanel.host.mods.SiteOff
import dev.catopanel.host.mods.Swap
import dev.catopanel.host.mods.ZipArchive
import dev.catopanel.host.mods.sha256
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.slf4j.LoggerFactory
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

@Serializable class PackView(val id: String, val version: String, val installedAt: Long)

@Serializable
class ModView(
    val id: String, val key: String, val name: String, val author: String? = null, val version: String? = null, val source: String, val enabled: Boolean,
    val installedAt: Long, val label: ClientLabel, val labelOverride: ClientLabel? = null, val labelNote: String? = null,
    /** Why it does not work as it is. */
    val problems: List<String>,
    /** Mods that are on and need this one. */
    val neededBy: List<String>,
    val configFiles: Int,
    val changedFiles: Int? = null,
)
@Serializable class ModsView(val pack: PackView? = null, val mods: List<ModView>, val untracked: List<String>, val note: String? = null)
@Serializable class NewestView(val versions: Map<String, String>, val problem: String? = null)

@Serializable
class StepView(
    val kind: StepKind, val key: String, val name: String, val author: String? = null, val version: String? = null, val from: String? = null, val neededBy: String? = null,
    val label: ClientLabel, val files: List<String>, val skipped: List<String>, val bytes: Long, val source: String? = null,
)
@Serializable class PlanView(val id: String, val hash: String, val expiresAt: Long, val steps: List<StepView>, val warnings: List<String>)

/** What the database knows about one mod. The BepInEx pack is one of these too, with [PACK_KEY]. */
class ModRecord(
    val id: String, val key: String, val namespace: String?, val name: String, val version: String?, val source: String, val enabled: Boolean,
    val label: ClientLabel, val override: ClientLabel?, val note: String, val installedAt: Long, val requires: List<ModRef>,
    /** Path to hash. Those of a mod start with `plugins/`, `patchers/` or `config/`; those of the pack are in `game`. */
    val files: Map<String, String>,
) {
    /** Null for an uploaded file. */
    val site get() = ModSite.entries.firstOrNull { it.name == source }
    fun held() = HeldMod(key, version?.let(ModVersion::parse), enabled, requires)
    fun inArea(area: String) = files.filterKeys { it.startsWith("$area/") }.mapKeys { it.key.removePrefix("$area/") }
}

/** Call inside a transaction. */
fun loadMods(serverId: String): List<ModRecord> {
    val requires = (Mods innerJoin ModDependencies).selectAll().where { Mods.serverId eq serverId }
        .groupBy({ it[Mods.id] }) { checkNotNull(ModRef.parse("${it[ModDependencies.packageKey]}-${it[ModDependencies.minVersion]}")) }
    val files = (Mods innerJoin ModFiles).selectAll().where { Mods.serverId eq serverId }.groupBy({ it[Mods.id] }) { it[ModFiles.path] to it[ModFiles.sha256] }
    return Mods.selectAll().where { Mods.serverId eq serverId }.map { row ->
        val id = row[Mods.id]
        ModRecord(
            id, row[Mods.packageKey], row[Mods.namespace], row[Mods.name], row[Mods.version], row[Mods.sourceKind], row[Mods.state] == ENABLED,
            ClientLabel.valueOf(row[Mods.clientLabel]), row[Mods.labelOverride]?.let(ClientLabel::valueOf), row[Mods.labelNote], row[Mods.installedAt],
            requires[id].orEmpty(), files[id].orEmpty().toMap(),
        )
    }
}

/** Call inside a transaction. Mods that are on and that players may need as well. */
fun clientMods(serverId: String): List<String> = Mods.selectAll().where { (Mods.serverId eq serverId) and (Mods.state eq ENABLED) }
    .filter { it[Mods.packageKey] != PACK_KEY && ClientLabel.valueOf(it[Mods.labelOverride] ?: it[Mods.clientLabel]).mayNeedClient }.map { it[Mods.name] }

private const val ENABLED = "ENABLED"
private const val DISABLED = "DISABLED"
private fun stateOf(enabled: Boolean) = if (enabled) ENABLED else DISABLED

/**
 * Someone may move a mod's folder by hand. Then the disk is right, and the records follow it.
 * Returns the mods whose folders are gone.
 */
suspend fun followDisk(db: PanelDatabase, serverId: String, files: ServerFiles): List<ModRecord> {
    val missing = ArrayList<ModRecord>()
    val switched = HashMap<String, Boolean>()
    for (mod in db.query { loadMods(serverId) }) {
        val areas = ModPlaces.AREAS.filter { mod.inArea(it).isNotEmpty() }
        if (mod.key == PACK_KEY || areas.isEmpty()) continue
        fun there(enabled: Boolean) = areas.any { files.info(ModPlaces.folder(mod.key, it, enabled)) != null }
        if (there(mod.enabled)) continue
        if (there(!mod.enabled)) switched[mod.id] = !mod.enabled else missing += mod
    }
    if (switched.isNotEmpty()) db.query { for ((id, enabled) in switched) Mods.update({ Mods.id eq id }) { it[state] = stateOf(enabled) } }
    return missing
}

/** Folders and DLLs that the game loads and the panel did not put there. */
fun untracked(files: ServerFiles, mods: Collection<ModRecord>): List<String> {
    val known = mods.map { it.key }.toSet()
    val pack = mods.firstOrNull { it.key == PACK_KEY }?.files.orEmpty().keys
    return ModPlaces.AREAS.flatMap { area ->
        files.list("game/BepInEx/$area").orEmpty()
            .filter { (name, info) -> name !in known && "BepInEx/$area/$name" !in pack && pack.none { it.startsWith("BepInEx/$area/$name/") } && (info == null || info.folder || name.endsWith(".dll", ignoreCase = true)) }
            .map { "$area/${it.name}" }
    }
}

/**
 * Mods of the servers. Adding one is done in two steps, so that a person sees everything it brings before any of it can
 * run: [plan] downloads and inspects, [install] unpacks exactly what was shown.
 */
class ModService(
    private val db: PanelDatabase, private val clock: Clock, private val host: HostSystem, private val monitor: Monitor, private val scope: CoroutineScope,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val operations = OperationStore(db, clock)

    // ---- looking ----

    /** @param deep also compares every file with what was installed */
    suspend fun view(serverId: String, deep: Boolean = false, note: String? = null): ModsView = onDisk {
        val files = host.files(serverId)
        // During a change the folders are on the move.
        val missing = if (db.query { operations.active(serverId) } == null) followDisk(db, serverId, files) else emptyList()
        val all = db.query { if (liveServer(serverId) == null) throw notFound() else loadMods(serverId) }
        val held = all.associate { it.key to it.held() }
        val pack = all.firstOrNull { it.key == PACK_KEY }
        val mods = all.filter { it.key != PACK_KEY }.sortedBy { it.name.lowercase() }
        ModsView(
            pack?.let { PackView(it.id, it.version.orEmpty(), it.installedAt) },
            mods.map { mod ->
                ModView(
                    mod.id, mod.key, mod.name, mod.namespace, mod.version, mod.source, mod.enabled, mod.installedAt, mod.override ?: mod.label, mod.override, mod.note.ifEmpty { null },
                    (if (missing.any { it.id == mod.id }) listOf("Its files are gone. Add it again or remove it.") else emptyList()) + modProblems(mod.held(), held),
                    mods.filter { other -> other.enabled && other.requires.any { it.key == mod.key } }.map { it.name },
                    mod.inArea("config").size,
                    if (deep) ModPlaces.AREAS.sumOf { area -> mod.inArea(area).count { (path, hash) -> ModPlaces.hash(files, "${ModPlaces.folder(mod.key, area, mod.enabled)}/$path") != hash } } else null,
                )
            },
            untracked(files, all), note,
        )
    }

    suspend fun reconcile(actor: Actor, serverId: String): ModsView = view(serverId, deep = true).also {
        db.query { audit(clock.now(), actor, "mods.check", serverId) }
        monitor.reload(monitor.get(serverId))
    }

    /** What the sites have now, each asked only for the mods that came from it. For a file with a known author that is Thunderstore. */
    suspend fun newest(serverId: String): NewestView {
        val mods = db.query { loadMods(serverId) }.filter { it.namespace != null }
        return withContext(Dispatchers.IO) {
            val found = HashMap<String, String>()
            val down = LinkedHashMap<ModSite, String>()
            for (mod in mods) {
                val site = mod.site ?: ModSite.THUNDERSTORE
                // If it is down, asking for the others takes long and gives the same.
                if (site in down) continue
                try {
                    found[mod.key] = host.packages(site).newest(checkNotNull(mod.namespace), mod.name).version
                } catch (_: NoSuchPackage) {
                    continue
                } catch (_: OddVersion) {
                    continue
                } catch (e: ModProblem) {
                    down[site] = e.message.orEmpty()
                }
            }
            NewestView(found, down.values.joinToString(" ").ifEmpty { null })
        }
    }

    // ---- planning ----

    private class Part(val step: ModStep, val version: PackageVersion?, val source: String, val archive: Path?, val inspected: ModArchive?, val label: ClientLabel, val requires: List<ModRef>, val bytes: Long) {
        val key get() = step.ref.key
        fun view() = StepView(
            step.kind, key, step.ref.name, step.ref.namespace.ifEmpty { null }, step.ref.version?.toString(), step.from?.toString(), step.neededBy, label,
            inspected?.layout?.targets?.values?.toList().orEmpty(), inspected?.layout?.skipped.orEmpty(), bytes, source.ifEmpty { null },
        )
    }

    private class Plan(val id: String, val serverId: String, val userId: String, val folder: Path, val expiresAt: Long, val mods: String, val parts: List<Part>, val warnings: List<String>) {
        /** Of everything the person was shown and everything that will be unpacked. */
        val hash = sha256Hex((listOf(id, serverId, mods) + parts.map { "${it.step} ${it.inspected?.sha256} ${it.inspected?.layout} ${it.label} ${it.source}" } + warnings).joinToString("\n"))
        fun view() = PlanView(id, hash, expiresAt, parts.map { it.view() }, warnings)
    }

    private val plans = ConcurrentHashMap<String, Plan>()

    /** Each plan may download a lot. */
    private val planning = Semaphore(2)
    private val tries = RateLimiter(10, 60_000, clock)

    private class Held(records: List<ModRecord>) {
        val mods = records.associate { it.key to it.held() }
        val sites = records.mapNotNull { mod -> mod.site?.let { mod.key to it } }.toMap()
    }

    /**
     * Asks one site after the other, but only if the one before says that it has no such mod. If a site is down, asking
     * the next would quietly give a mod from somewhere else.
     */
    private fun find(ref: ModRef, sites: List<ModSite>): PackageVersion {
        var none: NoSuchPackage? = null
        var off: SiteOff? = null
        for (site in sites) try {
            val from = host.packages(site)
            return if (ref.version == null) from.newest(ref.namespace, ref.name) else from.version(ref.namespace, ref.name, "${ref.version}")
        } catch (e: NoSuchPackage) {
            none = none ?: e
        } catch (e: SiteOff) {
            off = off ?: e
        }
        if (none != null && off == null && sites.size > 1) throw NoSuchPackage("Neither ${sites.joinToString(" nor ") { it.title }} has such a mod or version. Check the name, capital letters too.")
        throw none ?: checkNotNull(off)
    }

    private fun startingWith(vararg first: ModSite?) = (first.filterNotNull() + ModSite.entries).distinct()

    /** For a mod on Thunderstore or Hexium. An address says which. A name is looked for where the server's own copy came from, then on both. */
    suspend fun plan(actor: Actor, serverId: String, wanted: String): PlanView {
        val ref = ModRef.parse(wanted) ?: throw invalid("package", "Write it as Author-ModName, or paste the address of its page on Thunderstore or Hexium.")
        if (ref.key == PACK_KEY) throw invalid("package", "This is BepInEx itself. The panel installs and updates it for you.")
        return planned(actor, serverId) { folder, held ->
            val version = find(ref, ModSite.of(wanted)?.let(::listOf) ?: startingWith(held.sites[ref.key]))
            parts(folder, OfferedMod(ref.copy(version = ModVersion.parse(version.version)), version.requires), version, null, null, held)
        }
    }

    /** For a zip file. [fileName] tells the author, as in `Author-Mod-1.2.3.zip`, which the archive itself does not say. */
    suspend fun plan(actor: Actor, serverId: String, fileName: String, length: Long?, body: suspend () -> InputStream): PlanView = planned(actor, serverId) { folder, held ->
        if ((length ?: 0) > MAX_UPLOAD) throw tooLarge()
        val archive = folder.resolve("upload.zip")
        body().use { from ->
            Files.newOutputStream(archive).use { out ->
                val buffer = ByteArray(128 * 1024)
                var total = 0L
                while (true) {
                    val read = from.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > MAX_UPLOAD) throw tooLarge()
                    out.write(buffer, 0, read)
                }
            }
        }
        val inspected = ModArchive.inspect(archive)
        val manifest = inspected.manifest
        // Browsers add " (1)" to a second download of the same file.
        val stem = fileName.substringAfterLast('/').substringAfterLast('\\').removeSuffix(".zip").replace(Regex(""" ?\(\d+\)$"""), "")
        // In `my-first-mod.zip` the hyphens are only spaces, unless the archive says that it is called `mod`.
        val named = ModRef.parse(stem)?.takeIf { ModRef.isName(it.namespace) || it.name == manifest?.name }
        val name = manifest?.name ?: named?.name ?: stem.replace(Regex("[^A-Za-z0-9_]+"), "_").trim('_').take(60).ifEmpty { throw invalid("file", "Give the file a name with letters or digits.") }
        val ref = ModRef(named?.namespace?.takeIf { named.name == name }.orEmpty(), name, manifest?.version)
        parts(folder, OfferedMod(ref, manifest?.requires.orEmpty()), null, archive, inspected, held)
    }

    private suspend fun planned(actor: Actor, serverId: String, build: suspend (Path, Held) -> Pair<List<Part>, List<String>>): PlanView = planning.withPermit {
        tries.hit(actor.userId)?.let { throw tooMany(it) }
        withContext(Dispatchers.IO) {
            // One per person and server. The one before it is not coming back.
            plans.values.filter { it.expiresAt <= clock.now() || it.userId == actor.userId && it.serverId == serverId }.forEach(::drop)
            requireRoom()
            val folder = Files.createDirectory(host.paths.staging.resolve("plan-${UUID.randomUUID()}"))
            var kept = false
            try {
                val (held, before) = db.query { Held(loadMods(serverId)) to modFingerprint(serverId) }
                val (parts, warnings) = onDisk { build(folder, held) }
                val more = warnings + crossplayWarning(serverId, parts)
                val plan = Plan(UUID.randomUUID().toString(), serverId, actor.userId, folder, clock.now() + PLAN_MS, before, parts, more)
                plans[plan.id] = plan
                kept = true
                plan.view()
            } finally {
                if (!kept) deleteTree(folder)
            }
        }
    }

    private fun parts(folder: Path, wanted: OfferedMod, version: PackageVersion?, upload: Path?, inspectedUpload: ModArchive?, held: Held): Pair<List<Part>, List<String>> {
        if (wanted.ref.key == PACK_KEY) throw ModProblem("This is BepInEx itself. The panel installs and updates it for you.")
        val versions = HashMap<String, PackageVersion>()
        if (version != null) versions["${wanted.ref}"] = version
        val resolved = resolveMods(wanted, held.mods) { ref ->
            try {
                val found = find(ref, startingWith(held.sites[ref.key], version?.site))
                versions["$ref"] = found
                OfferedMod(ref, found.requires)
            } catch (_: NoSuchPackage) {
                null
            }
        }
        if (resolved.steps.isEmpty()) throw ModProblem(resolved.problems.first())
        val warnings = ArrayList(resolved.problems)
        var left = MAX_TOGETHER
        val parts = resolved.steps.mapIndexed { index, step ->
            if (step.kind == StepKind.ENABLE) return@mapIndexed Part(step, null, "", null, null, ClientLabel.UNKNOWN, emptyList(), 0)
            val found = versions["${step.ref}"]
            val archive = upload.takeIf { step.ref == wanted.ref } ?: folder.resolve("$index.zip").also {
                host.packages(checkNotNull(found).site).download(found, it, minOf(left, MAX_UPLOAD))
            }
            left -= Files.size(archive)
            if (left <= 0) throw ModProblem("This mod and what it needs are too large together.")
            requireRoom()
            val inspected = inspectedUpload.takeIf { step.ref == wanted.ref } ?: ModArchive.inspect(archive)
            val requires = found?.requires ?: inspected.manifest?.requires.orEmpty()
            if (inspected.layout.targets.isEmpty() && requires.isEmpty()) throw ModProblem("${step.ref.name} has no files that a server could use.")
            if (found?.deprecated == true) warnings += "${step.ref.name} is marked as deprecated on ${found.site.title}, so its author no longer looks after it."
            if (found?.forValheim == false) warnings += "${step.ref.name} is not listed for Valheim on ${found.site.title}. It may be made for another game."
            val before = held.sites[step.ref.key]
            if (found != null && before != null && before != found.site) {
                warnings += "The ${step.ref.name} on this server came from ${before.title}. This replaces it with the one from ${found.site.title}. Check that both are by the same author."
            } else if (found != null && before == null && version != null && version.site != found.site) {
                warnings += "${step.ref.name} comes from ${found.site.title}, because ${version.site.title} does not have the version that is needed."
            }
            if (found == null && inspected.manifest?.version == null) warnings += "This file does not say which version it is or what it needs. The panel cannot check that for you."
            val label = ClientLabel.of(found?.categories.orEmpty())
            if (label == ClientLabel.CLIENT) warnings += "${step.ref.name} is meant for the players' own games. The server does not need it."
            Part(step, found, found?.site?.name ?: "UPLOAD", archive, inspected, label, requires, Files.size(archive))
        }
        return parts to warnings
    }

    private suspend fun crossplayWarning(serverId: String, parts: List<Part>): List<String> {
        if (monitor.get(serverId).record?.settings?.crossplay != true) return emptyList()
        val names = parts.filter { it.step.kind != StepKind.ENABLE && it.label.mayNeedClient }.map { it.step.ref.name }
        return if (names.isEmpty()) emptyList() else listOf("Crossplay is on, and console players cannot install mods. They may not be able to join with: ${names.joinToString()}.")
    }

    private fun drop(plan: Plan) {
        plans.remove(plan.id)
        deleteTree(plan.folder)
    }

    /** Runs now and then, so that what nobody confirmed does not stay on the disk. */
    fun dropExpired() = plans.values.filter { it.expiresAt <= clock.now() }.forEach(::drop)

    suspend fun discard(actor: Actor, serverId: String, planId: String) = withContext(Dispatchers.IO) {
        plans[planId]?.takeIf { it.userId == actor.userId && it.serverId == serverId }?.let(::drop)
        Unit
    }

    // ---- changing ----

    /** @param dependencies false installs only the mod that was asked for */
    suspend fun install(actor: Actor, serverId: String, planId: String, hash: String, dependencies: Boolean): ModsView {
        val plan = plans[planId]?.takeIf { it.userId == actor.userId && it.serverId == serverId && it.expiresAt > clock.now() }
            ?: throw conflict("PLAN_EXPIRED", "This check is too old. Check the mod again.")
        if (plan.hash != hash) throw conflict("PLAN_CHANGED", "This is not what was checked. Check the mod again.")
        val parts = if (dependencies) plan.parts else plan.parts.filter { it.step.neededBy == null }
        val note = change(actor, serverId, "mods.install", plan.parts.first { it.step.neededBy == null }.step.ref.toString(), mapOf("changes" to parts.map { "${it.step.kind.name.lowercase()} ${it.step.ref}" })) { files ->
            if (db.query { modFingerprint(serverId) } != plan.mods) throw conflict("PLAN_CHANGED", "The server's mods have changed since you checked this one. Check it again.")
            val records = db.query { loadMods(serverId) }.associateBy { it.key }
            var kept = 0
            val moves = ArrayList<Move>()
            val placed = HashMap<String, List<PlacedFile>>()
            for (part in parts) {
                val record = records[part.key]
                if (part.step.kind == StepKind.ENABLE) {
                    moves += switch(files, checkNotNull(record), true)
                    continue
                }
                val archive = checkNotNull(part.archive)
                val inspected = checkNotNull(part.inspected)
                if (sha256(archive) != inspected.sha256) throw ModProblem("The archive has changed since it was checked.")
                val unpacked = Files.createDirectories(plan.folder.resolve("files/${part.key}"))
                val content = ZipArchive.open(archive).use { it.extract(inspected.layout.targets, unpacked) }
                placed[part.key] = content
                val ready = "${Swap.WORK}/new/${part.key}"
                for (file in content) files.moveIn(unpacked.resolve(file.path), "$ready/${file.path}")
                val on = stays(part, record)
                for (area in ModPlaces.AREAS) {
                    // Also when it is off: a folder left there by hand would be loaded beside the new one.
                    for (enabled in listOf(true, false)) ModPlaces.retire(files, part.key, area, enabled, record?.inArea(area).orEmpty(), moves).let { moves += it.moves; kept += it.kept }
                    if (content.any { it.path.startsWith("$area/") }) moves += Move("$ready/$area", ModPlaces.folder(part.key, area, on))
                }
                for (file in content) if (file.path.startsWith("config/")) {
                    val target = ModPlaces.CONFIG + file.path.removePrefix("config")
                    if (files.info(target) == null && moves.none { it.to == target }) moves += Move("$ready/${file.path}", target)
                }
            }
            Change(moves, keptNote(kept)) {
                for (part in parts) if (part.step.kind == StepKind.ENABLE) setState(records.getValue(part.key).id, true) else save(actor, serverId, part, records[part.key], placed.getValue(part.key))
            }
        }
        withContext(Dispatchers.IO) { drop(plan) }
        return view(serverId, note = note)
    }

    /** An update of a mod that is off leaves it off. */
    private fun stays(part: Part, record: ModRecord?) = part.step.neededBy != null || record?.enabled != false

    /** Call inside a transaction. */
    private fun save(actor: Actor, serverId: String, part: Part, old: ModRecord?, files: List<PlacedFile>) {
        val modId = old?.id ?: UUID.randomUUID().toString()
        ModFiles.deleteWhere { ModFiles.modId eq modId }
        ModDependencies.deleteWhere { ModDependencies.modId eq modId }
        if (old == null) Mods.insert {
            it[id] = modId
            it[Mods.serverId] = serverId
            it[packageKey] = part.key
            it[namespace] = part.step.ref.namespace.ifEmpty { null }
            it[name] = part.step.ref.name
            it[state] = ENABLED
            it[sourceKind] = part.source
            it[clientLabel] = part.label.name
            it[installedAt] = clock.now()
        }
        Mods.update({ Mods.id eq modId }) {
            it[version] = part.step.ref.version?.toString()
            it[sourceKind] = part.source
            it[archiveSha256] = part.inspected?.sha256
            it[state] = stateOf(stays(part, old))
            it[clientLabel] = part.label.name
            it[installedBy] = actor.userId
            it[installedAt] = clock.now()
        }
        for (file in files) ModFiles.insert {
            it[ModFiles.modId] = modId
            it[path] = file.path
            it[sha256] = file.sha256
            it[size] = file.size
            it[kind] = if (file.path.startsWith("config/")) "CONFIG" else "FILE"
        }
        for ((key, needs) in part.requires.groupBy { it.key }) ModDependencies.insert {
            it[ModDependencies.modId] = modId
            it[packageKey] = key
            it[minVersion] = "${needs.mapNotNull { need -> need.version }.max()}"
        }
    }

    private fun setState(modId: String, enabled: Boolean) = Mods.update({ Mods.id eq modId }) { it[state] = stateOf(enabled) }

    private fun switch(files: ServerFiles, mod: ModRecord, enabled: Boolean): List<Move> = ModPlaces.AREAS
        .filter { files.info(ModPlaces.folder(mod.key, it, mod.enabled)) != null }
        .map { Move(ModPlaces.folder(mod.key, it, mod.enabled), ModPlaces.folder(mod.key, it, enabled)) }

    private suspend fun mod(serverId: String, modId: String) = db.query { loadMods(serverId) }.firstOrNull { it.id == modId } ?: throw notFound()

    suspend fun setEnabled(actor: Actor, serverId: String, modId: String, enabled: Boolean): ModsView {
        val mod = mod(serverId, modId)
        if (mod.key == PACK_KEY) throw conflict("NOT_A_MOD", "Run the server without mods to turn BepInEx off.")
        if (mod.enabled != enabled) change(actor, serverId, if (enabled) "mods.enable" else "mods.disable", mod.key) { files ->
            val now = mod(serverId, modId)
            Change(if (now.enabled == enabled) emptyList() else switch(files, now, enabled)) { setState(modId, enabled) }
        }
        return view(serverId)
    }

    /** @param label null goes back to what the author says */
    suspend fun setLabel(actor: Actor, serverId: String, modId: String, label: ClientLabel?, note: String): ModsView {
        if (note.length > 200) throw invalid("labelNote", "Use at most 200 characters.")
        db.query {
            val mod = loadMods(serverId).firstOrNull { it.id == modId && it.key != PACK_KEY } ?: throw notFound()
            Mods.update({ Mods.id eq modId }) { it[labelOverride] = label?.name; it[labelNote] = if (label == null) "" else note.trim() }
            audit(clock.now(), actor, "mods.label", serverId, mod.key, diff = mapOf("label" to listOf((mod.override ?: mod.label).name, (label ?: mod.label).name)))
        }
        return view(serverId)
    }

    suspend fun remove(actor: Actor, serverId: String, modId: String, configs: Boolean): ModsView {
        val mod = mod(serverId, modId)
        val note = if (mod.key == PACK_KEY) removePack(actor, serverId, modId) else change(actor, serverId, "mods.remove", "${mod.key} ${mod.version.orEmpty()}".trim(), mapOf("configs" to listOf(if (configs) "removed" else "kept"))) { files ->
            val now = mod(serverId, modId)
            val retired = ModPlaces.AREAS.map { ModPlaces.retire(files, now.key, it, now.enabled, now.inArea(it)) }
            val settings = if (!configs) emptyList() else now.inArea("config").keys.filter { files.info("${ModPlaces.CONFIG}/$it") != null }.map { Move("${ModPlaces.CONFIG}/$it", "${Swap.WORK}/old/config/$it") }
            Change(retired.flatMap { it.moves } + settings, keptNote(retired.sumOf { it.kept })) { Mods.deleteWhere { Mods.id eq modId } }
        }
        return view(serverId, note = note)
    }

    private suspend fun removePack(actor: Actor, serverId: String, modId: String): String? {
        val runtime = monitor.get(serverId)
        val status = withContext(Dispatchers.IO) { monitor.ask(runtime) }
        if (status?.ended != true) throw conflict("SERVER_RUNNING", "Stop the server first.")
        if (runtime.record?.settings?.runner != Runner.VANILLA) throw conflict("PACK_IN_USE", "Set the server to run without mods first.")
        change(actor, serverId, "mods.pack.remove", PACK_KEY) { files ->
            // Its settings stay, as with every other mod.
            val going = mod(serverId, modId).files.keys.filter { !it.startsWith("BepInEx/config/") && files.info("game/$it") != null }
            Change(going.map { Move("game/$it", "${Swap.WORK}/old/pack/$it") }) { Mods.deleteWhere { Mods.id eq modId } }
        }
        check(withContext(Dispatchers.IO) { PackInstaller.state(host.files(serverId)) } == BepInExState.NOT_INSTALLED)
        return null
    }

    private fun keptNote(files: Int) = if (files == 0) null else "$files ${if (files == 1) "file" else "files"} that did not come with the mod, or had been changed, went to mods-disabled/kept.files."

    /** @property record runs in the transaction that also ends the operation */
    private class Change(val moves: List<Move>, val note: String? = null, val record: () -> Unit)

    /**
     * One change as an operation, so that nothing else happens to the server meanwhile. The renames are saved before the
     * first of them. Returns what the person should know about it. If the panel dies, [Lifecycle.resume] takes them back, unless the records say that all is done.
     */
    private suspend fun change(actor: Actor, serverId: String, action: String, target: String, diff: Map<String, List<String>> = emptyMap(), prepare: suspend (ServerFiles) -> Change): String? {
        val runtime = monitor.get(serverId)
        // Not in the request's own coroutine: closing the browser must not stop it half-way.
        var note: String? = null
        val problem = scope.async(Dispatchers.IO) {
            var operation = try {
                db.query {
                    if (liveServer(serverId) == null) throw notFound()
                    operations.begin(serverId, OperationKind.MODS, actor.userId)
                }
            } catch (e: ProblemException) {
                return@async e
            }
            monitor.setOperation(runtime, operation)
            val files = host.files(serverId)
            try {
                onDisk {
                    // Left by a change that was complete.
                    files.delete(Swap.WORK)
                    val change = prepare(files)
                    operation = operation.copy(detail = operation.detail.copy(moves = change.moves))
                    operations.save(operation)
                    Swap.apply(files, change.moves)
                    val done = operation.copy(state = OperationState.SUCCEEDED, detail = OperationDetail(message = change.note), finishedAt = clock.now())
                    db.query {
                        change.record()
                        audit(clock.now(), actor, action, serverId, target.take(1024), diff = diff)
                        operations.write(done)
                    }
                    operation = done
                    note = change.note
                }
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val shown = e as? ProblemException ?: ProblemException(HttpStatusCode.InternalServerError, "MODS_FAILED", "The mods could not be changed. The panel's log has the details.").also { log.error("{} of {} failed", action, serverId, e) }
                operation = operation.copy(state = OperationState.FAILED, finishedAt = clock.now(), detail = operation.detail.copy(message = shown.title + undoMoves(files, operation, log)))
                db.query {
                    audit(clock.now(), actor, action, serverId, target.take(1024), AuditOutcome.FAILED)
                    operations.write(operation)
                }
                shown
            }.also {
                try {
                    files.delete(Swap.WORK)
                } catch (e: Exception) {
                    // The next change begins with this.
                    log.warn("The work folder of {} could not be deleted", serverId, e)
                }
                val message = operation.detail.message
                runtime.console.note(if (it == null) "${NOTES.getValue(action)}: $target, by ${actor.username}${message?.let { ". $it" }.orEmpty()}" else "Mods not changed: $target. ${it.title}", clock.now())
                monitor.reload(runtime)
            }
        }.await()
        if (problem != null) throw problem
        return note
    }

    // ---- shared steps ----

    private suspend fun <T> onDisk(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: FileRefused) {
            throw conflict("FILE_REFUSED", e.message ?: "This file cannot be used.")
        } catch (_: ChangedOnDisk) {
            throw conflict("CHANGED_ON_DISK", "Someone changed the mod's files at the same time. Try again.")
        } catch (e: ModProblem) {
            e.cause?.let { log.warn(e.message, it) }
            throw ProblemException(HttpStatusCode.BadRequest, "BAD_MOD", e.message ?: "This mod cannot be used.")
        }
    }

    private fun requireRoom() {
        val free = host.resources.host()?.diskFree ?: return
        if (free < host.minFreeDiskBytes) throw conflict("DISK_FULL", "There is not enough free disk space for this.")
    }

    private fun tooLarge() = ProblemException(HttpStatusCode.PayloadTooLarge, "TOO_LARGE", "The file is larger than ${MAX_UPLOAD / (1024 * 1024)} MB.")

    private companion object {
        val NOTES = mapOf("mods.install" to "Mod installed", "mods.enable" to "Mod turned on", "mods.disable" to "Mod turned off", "mods.remove" to "Mod removed", "mods.pack.remove" to "BepInEx removed")
        const val PLAN_MS = 15 * 60_000L
        const val MAX_UPLOAD = ModLimits.ARCHIVE_BYTES
        const val MAX_TOGETHER = 1024L * 1024 * 1024
    }
}

/**
 * Takes back what an operation had moved. Returns what to add to its message: nothing, if all is as before.
 * What cannot be taken back stays on the disk, where a person can find it.
 */
fun undoMoves(files: ServerFiles, operation: Operation, log: org.slf4j.Logger): String {
    val moves = operation.detail.moves
    if (moves.isEmpty()) return ""
    return try {
        Swap.undo(files, moves)
        ""
    } catch (e: Exception) {
        log.error("The mods of {} could not be put back", operation.serverId, e)
        val rest = "mods-disabled/unfinished.${operation.id.take(8)}"
        try { files.move(Swap.WORK, rest) } catch (e: IOException) { log.warn("Nor moved", e) } catch (e: FileRefused) { log.warn("Nor moved", e) }
        " Not everything could be put back. The rest is in $rest."
    }
}
