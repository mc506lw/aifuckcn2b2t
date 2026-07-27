package mc506lw.aifuckcn2b2t.service

import mc506lw.aifuckcn2b2t.Aifuckcn2b2t
import org.bukkit.Bukkit
import java.io.BufferedWriter
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.concurrent.Executors
import java.util.function.Consumer

class AuditService(private val plugin: Aifuckcn2b2t) {
    private val executor = Executors.newSingleThreadExecutor()

    fun log(type: String, values: Map<String, Any?> = emptyMap()) {
        val record = buildString {
            append("{\"time\":\"").append(escape(ZonedDateTime.now().toString())).append("\",")
            append("\"type\":\"").append(escape(type)).append("\"")
            values.forEach { (key, value) -> append(",\"").append(escape(key)).append("\":\"").append(escape(value?.toString().orEmpty())).append("\"") }
            append('}')
        }
        plugin.logger.info("[$type] ${values.entries.joinToString(" ") { "${it.key}=${it.value}" }}")
        executor.execute {
            val directory = plugin.dataFolder.toPath().resolve(plugin.config.getString("audit.directory", "logs")!!)
            Files.createDirectories(directory)
            val file = directory.resolve("audit-${LocalDate.now()}.log")
            Files.newBufferedWriter(file, StandardOpenOption.CREATE, StandardOpenOption.APPEND).use { writer ->
                writer.write(record)
                writer.newLine()
            }
        }
    }

    fun notifyOperators(message: String) {
        Bukkit.getGlobalRegionScheduler().run(plugin, Consumer {
            Bukkit.getOnlinePlayers().filter { it.hasPermission("aifuckcn2b2t.notify") }.forEach { it.sendMessage(message) }
        })
    }

    fun close() = executor.shutdown()

    private fun escape(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r")
}
