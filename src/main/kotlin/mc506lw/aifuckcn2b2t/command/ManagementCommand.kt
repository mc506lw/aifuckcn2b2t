package mc506lw.aifuckcn2b2t.command

import mc506lw.aifuckcn2b2t.Aifuckcn2b2t
import net.kyori.adventure.text.Component
import org.bukkit.command.Command
import org.bukkit.command.CommandMap
import org.bukkit.command.CommandSender

class ManagementCommand(private val plugin: Aifuckcn2b2t) : Command(
    plugin.config.getString("management-command.name")!!.lowercase(),
    "",
    "/${plugin.config.getString("management-command.name")} reload",
    plugin.config.getStringList("management-command.aliases")
) {
    init {
        permission = "aifuckcn2b2t.admin.reload"
        permissionMessage(Component.empty())
    }

    fun registerOn(commandMap: CommandMap) {
        commandMap.register(plugin.name.lowercase(), this)
    }

    override fun execute(sender: CommandSender, label: String, args: Array<out String>): Boolean {
        if (!testPermissionSilent(sender)) return true
        if (args.firstOrNull()?.equals("reload", true) == true) {
            plugin.reloadConfig()
            sender.sendMessage("§aAIFuckCn2b2t 配置已重载。管理命令名称或别名将在下次重启后生效。")
            return true
        }
        return true
    }
}
