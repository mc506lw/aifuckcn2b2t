package mc506lw.aifuckcn2b2t

import mc506lw.aifuckcn2b2t.command.ManagementCommand
import mc506lw.aifuckcn2b2t.service.AuditService
import mc506lw.aifuckcn2b2t.service.PlayerStateService
import mc506lw.aifuckcn2b2t.service.ReviewService
import mc506lw.aifuckcn2b2t.listener.ChatListener
import mc506lw.aifuckcn2b2t.listener.PlayerJoinListener
import mc506lw.aifuckcn2b2t.listener.MutedInteractionListener
import org.bukkit.plugin.java.JavaPlugin

class Aifuckcn2b2t : JavaPlugin() {
    lateinit var audit: AuditService
        private set
    lateinit var states: PlayerStateService
        private set
    lateinit var reviews: ReviewService
        private set

    override fun onEnable() {
        saveDefaultConfig()
        audit = AuditService(this)
        states = PlayerStateService(this, audit)
        reviews = ReviewService(this, states, audit)
        server.pluginManager.registerEvents(ChatListener(this), this)
        server.pluginManager.registerEvents(PlayerJoinListener(this), this)
        server.pluginManager.registerEvents(MutedInteractionListener(this), this)
        getCommand("aifuckcn2b2t")?.unregister(server.commandMap)
        ManagementCommand(this).registerOn(server.commandMap)
        reviews.start()
    }

    override fun onDisable() {
        reviews.stop()
        states.save()
        audit.close()
    }
}
