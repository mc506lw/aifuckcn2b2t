package mc506lw.aifuckcn2b2t.service

import mc506lw.aifuckcn2b2t.Aifuckcn2b2t
import mc506lw.aifuckcn2b2t.model.PlayerState
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class PlayerStateService(private val plugin: Aifuckcn2b2t, private val audit: AuditService) {
    private val file = File(plugin.dataFolder, "players.yml")
    private val states = ConcurrentHashMap<UUID, PlayerState>()
    private val joinTimes = ConcurrentHashMap<UUID, Long>()

    init {
        val config = YamlConfiguration.loadConfiguration(file)
        config.getKeys(false).forEach { key -> runCatching {
            val id = UUID.fromString(key)
            states[id] = PlayerState(config.getInt("$key.points"), config.getLong("$key.muted-until"), config.getLong("$key.flood-until"), config.getStringList("$key.triggered-levels").toMutableSet())
        } }
    }

    fun get(id: UUID): PlayerState = states.computeIfAbsent(id) { PlayerState() }
    fun isMuted(id: UUID): Boolean = get(id).mutedUntil > System.currentTimeMillis()
    fun isFloodIsolated(id: UUID): Boolean = get(id).floodUntil > System.currentTimeMillis()

    fun recordJoin(player: Player) {
        joinTimes[player.uniqueId] = System.currentTimeMillis()
    }

    fun isMonitored(player: Player): Boolean {
        if (!plugin.config.getBoolean("review.target.new-players-only")) return false
        if (player.hasPermission(plugin.config.getString("review.target.bypass-permission")!!)) return false
        val joinTime = joinTimes[player.uniqueId] ?: return true
        val thresholdMs = plugin.config.getLong("new-player.playtime-threshold-minutes") * 60_000L
        return System.currentTimeMillis() - joinTime < thresholdMs
    }

    fun beginFlood(player: Player) {
        val state = get(player.uniqueId)
        state.floodUntil = System.currentTimeMillis() + plugin.config.getLong("review.aggregation.overflow.duration-seconds") * 1000
        save()
        audit.log("flood_isolation", mapOf("player" to player.name, "uuid" to player.uniqueId, "until" to state.floodUntil))
        audit.notifyOperators("§c[AIFuckCn2b2t] ${player.name} 因短时间大量发言进入阿瓦隆隔离。")
    }

    fun violation(player: Player, reason: String) {
        val state = get(player.uniqueId)
        state.points += plugin.config.getInt("punishments.points-per-violation")
        val muteAt = plugin.config.getInt("punishments.mute-at-points")
        if (muteAt > 0 && state.points >= muteAt) {
            val times = state.points / muteAt
            state.mutedUntil = maxOf(state.mutedUntil, System.currentTimeMillis()) + plugin.config.getLong("punishments.mute-base-minutes") * times * 60_000
        }
        save()
        audit.log("ai_violation", mapOf("player" to player.name, "uuid" to player.uniqueId, "reason" to reason, "points" to state.points, "mutedUntil" to state.mutedUntil))
        audit.notifyOperators("§c[AIFuckCn2b2t] ${player.name} 违规：$reason，当前积分：${state.points}")
    }

    fun save() {
        val config = YamlConfiguration()
        states.forEach { (id, state) ->
            config.set("$id.points", state.points)
            config.set("$id.muted-until", state.mutedUntil)
            config.set("$id.flood-until", state.floodUntil)
            config.set("$id.triggered-levels", state.triggeredLevels.toList())
        }
        config.save(file)
    }
}
