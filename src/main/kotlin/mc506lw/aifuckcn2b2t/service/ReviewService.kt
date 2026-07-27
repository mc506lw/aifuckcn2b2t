package mc506lw.aifuckcn2b2t.service

import mc506lw.aifuckcn2b2t.Aifuckcn2b2t
import mc506lw.aifuckcn2b2t.model.AiVerdict
import mc506lw.aifuckcn2b2t.model.QueuedMessage
import mc506lw.aifuckcn2b2t.model.ReviewBatch
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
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
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).version(HttpClient.Version.HTTP_1_1).build()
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
        // 立即向发言者本人显示假回显，让其误以为消息已发送
        avalon(player, message, "pending")
        val entry = QueuedMessage(message, plain)
        val batch = pending.computeIfAbsent(player.uniqueId) { mutableListOf() }
        synchronized(batch) {
            batch += entry
            val countLimit = plugin.config.getInt("review.aggregation.max-pending-messages")
            val characterLimit = plugin.config.getInt("review.aggregation.max-pending-characters")
            if (batch.size >= countLimit || batch.sumOf { it.plain.length } >= characterLimit) {
                cancelPlayer(player.uniqueId)
                states.beginFlood(player)
                // 已经在上面发了假回显，这里不再重复发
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
            states.violation(player, verdict.reason)
            audit.log("ai_violation_messages", mapOf("player" to player.name, "reason" to verdict.reason, "messages" to batch.messages.joinToString(" | ") { it.plain }))
        } else {
            // 发言者本人已看到假回显，只需给其他玩家广播
            batch.messages.forEach { msg ->
                Bukkit.getOnlinePlayers().filter { it != player }.forEach { it.sendMessage(msg.component) }
            }
            audit.log("ai_allowed", mapOf("player" to player.name, "messages" to batch.messages.size))
        }
    }

    private fun completeFailure(batch: ReviewBatch) {
        val player = Bukkit.getPlayer(batch.playerId) ?: return
        if (plugin.config.getString("review.failure.request-error") == "fail-closed") {
            // 发言者已看到假回显，无需额外操作
        } else {
            batch.messages.forEach { msg ->
                Bukkit.getOnlinePlayers().filter { it != player }.forEach { it.sendMessage(msg.component) }
            }
        }
    }

    private fun askAi(batch: ReviewBatch): AiVerdict {
        val prompt = plugin.config.getString("ai.system-prompt")!!
        val body = """{"model":"${json(plugin.config.getString("ai.model")!!)}","temperature":0,"stream":false,"messages":[{"role":"system","content":"${json(prompt)}"},{"role":"user","content":"${json(render(batch))}"}]}"""
        val debug = plugin.config.getBoolean("plugin.debug")
        if (debug) plugin.logger.info("[AI REQ] body=${body.take(500)}")
        val request = HttpRequest.newBuilder(URI.create(plugin.config.getString("ai.endpoint")!!))
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer ${plugin.config.getString("ai.api-key")}")
            .timeout(Duration.ofSeconds(plugin.config.getLong("ai.timeout-seconds")))
            .POST(HttpRequest.BodyPublishers.ofString(body)).build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        if (debug) plugin.logger.info("[AI RES] status=${response.statusCode()} body=${response.body().take(500)}")
        if (response.statusCode() !in 200..299) error("HTTP ${response.statusCode()}: ${response.body().take(200)}")
        val contentStr = extractContent(response.body())
        if (debug) plugin.logger.info("[AI CONTENT] $contentStr")
        val violation = contentStr.contains("\"violation\":true") || contentStr.contains("\"violation\": true")
        val reasonMatch = Regex("\"reason\"\\s*:\\s*\"([^\"]*)\"").find(contentStr)
        val reason = reasonMatch?.groupValues?.get(1)?.let(::unescape).orEmpty()
        if (debug && !violation && !contentStr.contains("false")) plugin.logger.warning("[AI PARSE FAIL] contentStr=$contentStr")
        return AiVerdict(violation, reason)
    }

    private fun render(batch: ReviewBatch): String = buildString {
        append("玩家：").append(batch.playerName).append("\n最近五分钟上下文：\n")
        batch.context.forEach { append("[").append(it.receivedAt).append("] ").append(it.plain).append('\n') }
        append("本次待发送消息：\n")
        batch.messages.forEach { append("[").append(it.receivedAt).append("] ").append(it.plain).append('\n') }
    }

    /** 将传统颜色代码 &0-&f, &#RRGGBB, § 转换为 MiniMessage 标签 */
    private fun convertToMiniMessage(input: String): String {
        val replaced = input.replace('§', '&')
        return LEGACY_COLOR_REGEX.replace(replaced) { match ->
            val code = match.groupValues[1]
            when {
                code.startsWith("#") -> "<color:$code>"
                else -> when (code) {
                    "0" -> "<black>"
                    "1" -> "<dark_blue>"
                    "2" -> "<dark_green>"
                    "3" -> "<dark_aqua>"
                    "4" -> "<dark_red>"
                    "5" -> "<dark_purple>"
                    "6" -> "<gold>"
                    "7" -> "<gray>"
                    "8" -> "<dark_gray>"
                    "9" -> "<blue>"
                    "a" -> "<green>"
                    "b" -> "<aqua>"
                    "c" -> "<red>"
                    "d" -> "<light_purple>"
                    "e" -> "<yellow>"
                    "f" -> "<white>"
                    "k" -> "<obfuscated>"
                    "l" -> "<bold>"
                    "m" -> "<strikethrough>"
                    "n" -> "<underlined>"
                    "o" -> "<italic>"
                    "r" -> "<reset>"
                    else -> ""
                }
            }
        }
    }

    private fun avalon(player: Player, component: Component, source: String) {
        val template = plugin.config.getString("messages.avalon-fake-message")!!
        val plain = PlainTextComponentSerializer.plainText().serialize(component)
        val formatted = template.replace("{player}", player.name).replace("{message}", plain)
        val miniStr = convertToMiniMessage(formatted)
        try {
            player.sendMessage(MiniMessage.miniMessage().deserialize(miniStr))
        } catch (e: Exception) {
            val fallback = formatted.replace(Regex("[&§][0-9a-fk-or#]"), "")
            player.sendMessage(Component.text(PlainTextComponentSerializer.plainText().serialize(Component.text(fallback))))
            plugin.logger.warning("[AIFuckCn2b2t] MiniMessage 解析失败: ${e.message}，已降级为纯文本")
        }
        audit.log("avalon", mapOf("player" to player.name, "source" to source))
    }

    private companion object {
        private val LEGACY_COLOR_REGEX = Regex("&([0-9a-fk-or]|#[0-9a-fA-F]{6})")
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

    /** 从 AI 响应 JSON 中提取 choices[0].message.content 的纯文本值 */
    private fun extractContent(responseBody: String): String {
        val marker = "\"content\":\""
        val ci = responseBody.indexOf(marker)
        if (ci < 0) error("Missing content key in: ${responseBody.take(200)}")
        val start = ci + marker.length
        val sb = StringBuilder()
        var i = start
        while (i < responseBody.length) {
            val c = responseBody[i]
            if (c == '\\') {
                sb.append(c)
                i++
                if (i < responseBody.length) { sb.append(responseBody[i]); i++ }
            } else if (c == '"') {
                break
            } else {
                sb.append(c)
                i++
            }
        }
        return unescape(sb.toString())
    }
}
