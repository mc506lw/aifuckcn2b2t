package mc506lw.aifuckcn2b2t.service

import mc506lw.aifuckcn2b2t.Aifuckcn2b2t
import mc506lw.aifuckcn2b2t.model.AiVerdict
import mc506lw.aifuckcn2b2t.model.QueuedMessage
import mc506lw.aifuckcn2b2t.model.ReviewBatch
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Consumer

class ReviewService(private val plugin: Aifuckcn2b2t, private val states: PlayerStateService, private val audit: AuditService) {
    private val scheduler = Executors.newScheduledThreadPool(2)
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
    private val pending = ConcurrentHashMap<UUID, MutableList<QueuedMessage>>()
    private val context = ConcurrentHashMap<UUID, ArrayDeque<QueuedMessage>>()
    private val timers = ConcurrentHashMap<UUID, ScheduledFuture<*>>()
    private val submitted = ConcurrentHashMap.newKeySet<UUID>()
    private val queue = ArrayDeque<ReviewBatch>()
    private val lock = Any()
    private val active = AtomicInteger(0)
    private var tokens = 0.0
    private var lastRefill = System.nanoTime()

    fun start() {
        tokens = plugin.config.getDouble("review.rate-limit.rpm")
        scheduler.scheduleAtFixedRate(::dispatch, 0, 100, TimeUnit.MILLISECONDS)
    }

    fun stop() {
        scheduler.shutdownNow()
        synchronized(lock) { queue.clear() }
        pending.clear()
    }

    fun accept(player: Player, message: Component, plain: String) {
        if (states.isFloodIsolated(player.uniqueId)) {
            avalon(player, message, "flood_isolation")
            audit.log("flood_message", mapOf("player" to player.name, "message" to plain))
            return
        }
        val entry = QueuedMessage(message, plain)
        val batch = pending.computeIfAbsent(player.uniqueId) { mutableListOf() }
        synchronized(batch) {
            batch += entry
            val countLimit = plugin.config.getInt("review.aggregation.max-pending-messages")
            val characterLimit = plugin.config.getInt("review.aggregation.max-pending-characters")
            if (batch.size >= countLimit || batch.sumOf { it.plain.length } >= characterLimit) {
                cancelPlayer(player.uniqueId)
                states.beginFlood(player)
                batch.forEach { avalon(player, it.component, "flood_threshold") }
                pending.remove(player.uniqueId)
                return
            }
        }
        val history = context.computeIfAbsent(player.uniqueId) { ArrayDeque() }
        synchronized(history) {
            history += entry
            trimContext(history)
        }
        timers.computeIfAbsent(player.uniqueId) {
            scheduler.schedule({ submit(player.uniqueId, player.name) }, plugin.config.getLong("review.aggregation.delay-seconds"), TimeUnit.SECONDS)
        }
    }

    private fun submit(id: UUID, name: String) {
        timers.remove(id)
        if (states.isFloodIsolated(id)) return
        val messages = pending.remove(id)?.let { synchronized(it) { it.toList() } } ?: return
        val history = context[id]?.let { synchronized(it) { it.toList() } } ?: messages
        synchronized(lock) {
            queue += ReviewBatch(id, name, messages, history)
        }
        submitted += id
        audit.log("ai_queued", mapOf("player" to name, "messages" to messages.size, "queueSize" to synchronized(lock) { queue.size }))
    }

    private fun dispatch() {
        refillTokens()
        val maxConcurrent = plugin.config.getInt("review.rate-limit.max-concurrent-requests")
        while (active.get() < maxConcurrent && tokens >= 1.0) {
            val batch = synchronized(lock) { queue.removeFirstOrNull() } ?: return
            tokens -= 1.0
            active.incrementAndGet()
            scheduler.execute { execute(batch) }
        }
    }

    private fun refillTokens() {
        val now = System.nanoTime()
        val elapsed = (now - lastRefill) / 1_000_000_000.0
        lastRefill = now
        val rpm = plugin.config.getDouble("review.rate-limit.rpm")
        tokens = minOf(rpm, tokens + elapsed * rpm / 60.0)
    }

    private fun execute(batch: ReviewBatch) {
        try {
            if (states.isFloodIsolated(batch.playerId)) return
            val verdict = askAi(batch)
            Bukkit.getGlobalRegionScheduler().run(plugin, Consumer { complete(batch, verdict) })
        } catch (exception: Exception) {
            audit.log("ai_error", mapOf("player" to batch.playerName, "error" to (exception.message ?: exception.javaClass.simpleName)))
            Bukkit.getGlobalRegionScheduler().run(plugin, Consumer { completeFailure(batch) })
        } finally {
            active.decrementAndGet()
            submitted.remove(batch.playerId)
        }
    }

    private fun complete(batch: ReviewBatch, verdict: AiVerdict) {
        val player = Bukkit.getPlayer(batch.playerId) ?: return
        if (states.isFloodIsolated(batch.playerId)) return
        if (verdict.violation) {
            batch.messages.forEach { avalon(player, it.component, "ai_violation") }
            states.violation(player, verdict.reason)
            audit.log("ai_violation_messages", mapOf("player" to player.name, "reason" to verdict.reason, "messages" to batch.messages.joinToString(" | ") { it.plain }))
        } else {
            batch.messages.forEach { Bukkit.broadcast(it.component) }
            audit.log("ai_allowed", mapOf("player" to player.name, "messages" to batch.messages.size))
        }
    }

    private fun completeFailure(batch: ReviewBatch) {
        val player = Bukkit.getPlayer(batch.playerId) ?: return
        if (plugin.config.getString("review.failure.request-error") == "fail-closed") {
            batch.messages.forEach { avalon(player, it.component, "ai_failure") }
        } else {
            batch.messages.forEach { Bukkit.broadcast(it.component) }
        }
    }

    private fun askAi(batch: ReviewBatch): AiVerdict {
        val prompt = plugin.config.getString("ai.system-prompt")!!
        val body = """{"model":"${json(plugin.config.getString("ai.model")!!)}","temperature":0,"messages":[{"role":"system","content":"${json(prompt)}"},{"role":"user","content":"${json(render(batch))}"}]}"""
        val request = HttpRequest.newBuilder(URI.create(plugin.config.getString("ai.endpoint")!!))
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer ${plugin.config.getString("ai.api-key")}")
            .timeout(Duration.ofSeconds(plugin.config.getLong("ai.timeout-seconds")))
            .POST(HttpRequest.BodyPublishers.ofString(body)).build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() !in 200..299) error("HTTP ${response.statusCode()}")
        val content = Regex("\\\"content\\\"\\s*:\\s*\\\"((?:\\\\.|[^\"])*)\\\"").find(response.body())?.groupValues?.get(1)?.let(::unescape)
            ?: error("Missing AI content")
        val violation = Regex("\\\"violation\\\"\\s*:\\s*(true|false)").find(content)?.groupValues?.get(1)?.toBooleanStrictOrNull() ?: error("Invalid violation JSON")
        val reason = Regex("\\\"reason\\\"\\s*:\\s*\\\"((?:\\\\.|[^\"])*)\\\"").find(content)?.groupValues?.get(1)?.let(::unescape).orEmpty()
        return AiVerdict(violation, reason)
    }

    private fun render(batch: ReviewBatch): String = buildString {
        append("玩家：").append(batch.playerName).append("\n最近五分钟上下文：\n")
        batch.context.forEach { append("[").append(it.receivedAt).append("] ").append(it.plain).append('\n') }
        append("本次待发送消息：\n")
        batch.messages.forEach { append("[").append(it.receivedAt).append("] ").append(it.plain).append('\n') }
    }

    private fun avalon(player: Player, component: Component, source: String) {
        player.sendMessage(plugin.config.getString("messages.avalon-fake-message")!!.replace("{player}", player.name).replace("{message}", component.toString()))
        audit.log("avalon", mapOf("player" to player.name, "source" to source))
    }

    private fun cancelPlayer(id: UUID) {
        timers.remove(id)?.cancel(false)
        synchronized(lock) { queue.removeIf { it.playerId == id } }
        submitted.remove(id)
    }

    private fun trimContext(history: ArrayDeque<QueuedMessage>) {
        val since = Instant.now().minusSeconds(plugin.config.getLong("review.context-window.duration-seconds"))
        while (history.firstOrNull()?.receivedAt?.isBefore(since) == true) history.removeFirst()
        val maximum = plugin.config.getInt("review.context-window.max-characters")
        while (history.sumOf { it.plain.length } > maximum) history.removeFirst()
    }

    private fun json(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r")
    private fun unescape(value: String): String = value.replace("\\n", "\n").replace("\\\"", "\"").replace("\\\\", "\\")
}
