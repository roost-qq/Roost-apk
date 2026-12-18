package io.github.roostqq.mobile

import com.dokar.quickjs.ModuleContent
import com.dokar.quickjs.ModuleImportType
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.moduleLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/**
 * Each invocation has a fresh runtime. Only signed APK assets on the selected module list
 * are readable. User content is a JSON import, never executable source or a path.
 */
internal class PluginEngine(private val read: (String) -> String) {
    private val sources = mutableMapOf<String, String>()

    @Synchronized
    private fun asset(path: String) = sources.getOrPut(path) { read(path) }

    fun run(plugin: Plugin, packet: JSONObject): JSONObject {
        val modules = when (plugin) {
            Plugin.ECHO, Plugin.DICE -> mapOf("selected" to "official/" + plugin.id + "/index.js")
            Plugin.TOOLS -> paths("demo-ext/server.mjs") + ("node:process" to "mobile/process.mjs")
            Plugin.KNOWLEDGE -> paths("knowledge/lib/chunk.mjs", "knowledge/lib/tokenize.mjs",
                "knowledge/lib/meta.mjs", "knowledge/lib/rank.mjs", "knowledge/lib/fuse.mjs",
                "knowledge/lib/render.mjs")
            Plugin.SCOPE -> paths("persona-scope/lib/card.js", "persona-scope-ext/lib/template.mjs")
        }
        val loader = moduleLoader {
            load { name, type ->
                when (type) {
                    ModuleImportType.Json if name == "packet" -> ModuleContent.Json(packet.toString())
                    ModuleImportType.Js -> modules[name]?.let { ModuleContent.Source(asset(it)) }
                    else -> null
                }
            }
        }
        val main = asset("mobile/" + when (plugin) {
            Plugin.ECHO, Plugin.DICE -> "command"
            Plugin.TOOLS -> "tools"
            Plugin.KNOWLEDGE -> "knowledge"
            Plugin.SCOPE -> "scope"
        } + ".mjs")
        return runBlocking {
            val js = QuickJs.create(Dispatchers.Unconfined, loader)
            try {
                js.evaluationTimeoutMillis = 1200
                js.memoryLimit = if (plugin == Plugin.KNOWLEDGE) 24L * 1024 * 1024 else 8L * 1024 * 1024
                js.evaluate<Unit>(main, asModule = true)
                JSONObject(js.evaluate<String>("globalThis.result"))
            } finally {
                js.close()
            }
        }
    }

    private fun paths(vararg paths: String) = paths.map { "official/$it" }.associateWith { it }
}
