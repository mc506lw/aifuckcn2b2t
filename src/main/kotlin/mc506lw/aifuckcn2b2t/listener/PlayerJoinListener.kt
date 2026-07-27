package mc506lw.aifuckcn2b2t.listener

import mc506lw.aifuckcn2b2t.Aifuckcn2b2t
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent

class PlayerJoinListener(private val plugin: Aifuckcn2b2t) : Listener {
    @EventHandler(priority = EventPriority.MONITOR)
    fun onJoin(event: PlayerJoinEvent) {
        plugin.states.recordJoin(event.player)
    }
}
