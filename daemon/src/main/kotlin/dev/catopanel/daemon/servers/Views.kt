package dev.catopanel.daemon.servers

import kotlinx.serialization.Serializable

@Serializable
data class PlayerView(val name: String, val since: Long)

@Serializable
data class PlayersView(val count: Int? = null, val players: List<PlayerView>? = null)

@Serializable
data class OperationView(
    val id: String,
    val kind: String,
    val state: String,
    val phase: String? = null,
    val step: String? = null,
    val percent: Double? = null,
    val message: String? = null,
    val startedAt: Long,
    val finishedAt: Long? = null,
)

@Serializable
data class ServerDetail(
    val id: String,
    val name: String,
    val state: String,
    val createdAt: Long,
    val desired: String,
    val notices: List<String>,
    val startedAt: Long? = null,
    val restarts: Int,
    val runner: String? = null,
    val world: String? = null,
    val port: Int? = null,
    val crossplay: Boolean? = null,
    val joinCode: String? = null,
    val gameVersion: String? = null,
    val gameBuild: String? = null,
    val packVersion: String? = null,
    val lastSaveAt: Long? = null,
    val players: PlayersView,
    val draft: Boolean,
    val restartRequired: Boolean,
    val operation: OperationView? = null,
)

@Serializable
data class SampleView(val at: Long, val cpuPercent: Double? = null, val memoryBytes: Long? = null, val cgroupMemoryBytes: Long? = null)

@Serializable
data class HostView(val cores: Int, val load: Double, val memoryTotal: Long, val memoryAvailable: Long, val diskTotal: Long, val diskFree: Long)

@Serializable
data class StatsView(val intervalMs: Long, val samples: List<SampleView>, val host: HostView? = null)

@Serializable
data class StatsUpdate(val sample: SampleView, val host: HostView? = null)
