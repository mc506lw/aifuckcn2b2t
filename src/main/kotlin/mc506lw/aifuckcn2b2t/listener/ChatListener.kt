package mc506lw.aifuckcn2b2t.listener

import io.papermc.paper.event.player.AsyncChatEvent
import mc506lw.aifuckcn2b2t.Aifuckcn2b2t
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener

class ChatListener(private val plugin: Aifuckcn2b2t) : Listener {
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onChat(event: AsyncChatEvent) {
        val player = event.player
        if (!plugin.states.isMonitored(player)) return
        event.isCancelled = true
        plugin.reviews.accept(player, event.message(), PlainTextComponentSerializer.plainText().serialize(event.message()))
    }
}
