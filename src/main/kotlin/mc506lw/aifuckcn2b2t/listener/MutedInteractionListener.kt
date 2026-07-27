package mc506lw.aifuckcn2b2t.listener

import io.papermc.paper.event.player.PlayerOpenSignEvent
import mc506lw.aifuckcn2b2t.Aifuckcn2b2t
import org.bukkit.Material
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.SignChangeEvent
import org.bukkit.event.inventory.PrepareAnvilEvent
import org.bukkit.event.player.PlayerCommandPreprocessEvent
import org.bukkit.event.player.PlayerEditBookEvent

class MutedInteractionListener(private val plugin: Aifuckcn2b2t) : Listener {
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onCommand(event: PlayerCommandPreprocessEvent) {
        if (!plugin.states.isMuted(event.player.uniqueId)) return
        val command = event.message.removePrefix("/").substringBefore(' ').lowercase()
        if (command !in plugin.config.getStringList("channels.private-message.commands")) return
        event.isCancelled = true
        record(event.player.name, "private_message", event.message)
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onSign(event: SignChangeEvent) {
        if (!plugin.states.isMuted(event.player.uniqueId)) return
        event.isCancelled = true
        record(event.player.name, "sign", event.lines().joinToString(" | ") { it.toString() })
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onBook(event: PlayerEditBookEvent) {
        if (!plugin.states.isMuted(event.player.uniqueId)) return
        event.isCancelled = true
        record(event.player.name, "book", event.newBookMeta.pages().joinToString(" | ") { it.toString() })
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onAnvil(event: PrepareAnvilEvent) {
        val player = event.view.player
        if (!plugin.states.isMuted(player.uniqueId)) return
        val result = event.result ?: return
        if (result.type == Material.AIR) return
        event.result = null
        record(player.name, "anvil", result.itemMeta.displayName()?.toString().orEmpty())
    }

    private fun record(player: String, channel: String, content: String) {
        plugin.audit.log("muted_channel_blocked", mapOf("player" to player, "channel" to channel, "content" to content))
        plugin.audit.notifyOperators("§c[AIFuckCn2b2t] 禁言玩家 $player 尝试通过 $channel 发送：$content")
    }
}
