package mc506lw.aifuckcn2b2t.model

import net.kyori.adventure.text.Component
import java.time.Instant
import java.util.UUID

data class QueuedMessage(
    val component: Component,
    val plain: String,
    val receivedAt: Instant = Instant.now()
)

data class ReviewBatch(
    val playerId: UUID,
    val playerName: String,
    val messages: List<QueuedMessage>,
    val context: List<QueuedMessage>
)

data class AiVerdict(val violation: Boolean, val reason: String)

data class PlayerState(
    var points: Int = 0,
    var mutedUntil: Long = 0,
    var floodUntil: Long = 0,
    val triggeredLevels: MutableSet<String> = mutableSetOf()
)
