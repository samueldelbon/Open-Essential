package com.craft.capturespace.data

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import com.craft.capturespace.App
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Native backup and migration: exports/imports a .zip with the SQLite database (after a WAL
 * checkpoint), files/captures/ and config.json (settings preferences and cloud API keys).
 */
object Backup {
    private const val DB_NAME = "space.db"
    private const val CONFIG_NAME = "config.json"
    private const val CAPTURES_PREFIX = "captures/"

    fun exportBackup(ctx: Context, uri: Uri): Boolean = try {
        val repo = App.instance.repo
        val settings = App.instance.settings
        val cloud = App.instance.cloud
        // Fold the WAL into space.db before copying it, so the archive has all recent writes.
        repo.checkpointWal()
        val dbFile = repo.databaseFile()
        val capturesDir = repo.capturesDir()
        val config = JSONObject()
            .put("version", 1)
            .put("created", System.currentTimeMillis())
            .put("settings", prefsToJson(settings.prefs))
            .put("cloud", prefsToJson(cloud.prefs))
            .put("types", JSONObject()
                .put("settings", typesToJson(settings.prefs))
                .put("cloud", typesToJson(cloud.prefs)))
        val out = ctx.contentResolver.openOutputStream(uri) ?: return false
        ZipOutputStream(BufferedOutputStream(out)).use { zip ->
            if (dbFile.exists()) {
                zip.putNextEntry(ZipEntry(DB_NAME))
                dbFile.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry(CONFIG_NAME))
            zip.write(config.toString(2).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            if (capturesDir.exists()) {
                capturesDir.walkTopDown().filter { it.isFile }.forEach { f ->
                    val rel = f.relativeTo(capturesDir).invariantSeparatorsPath
                    zip.putNextEntry(ZipEntry(CAPTURES_PREFIX + rel))
                    f.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
        }
        true
    } catch (_: Exception) {
        false
    }

    fun importBackup(ctx: Context, uri: Uri): Boolean {
        val tmp = File(ctx.cacheDir, "backup-restore").apply {
            deleteRecursively()
            mkdirs()
        }
        val tmpDb = File(tmp, DB_NAME)
        val tmpConfig = File(tmp, CONFIG_NAME)
        val tmpCaptures = File(tmp, "captures").apply { mkdirs() }
        try {
            val input = ctx.contentResolver.openInputStream(uri) ?: return false
            ZipInputStream(BufferedInputStream(input)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) {
                        zip.closeEntry()
                        continue
                    }
                    val name = entry.name.replace('\\', '/')
                    when {
                        name == DB_NAME -> tmpDb.outputStream().use { zip.copyTo(it) }
                        name == CONFIG_NAME -> tmpConfig.outputStream().use { zip.copyTo(it) }
                        name.startsWith(CAPTURES_PREFIX) -> {
                            val rel = name.removePrefix(CAPTURES_PREFIX).trimStart('/')
                            if (rel.isNotEmpty() && !rel.contains("..")) {
                                val target = File(tmpCaptures, rel)
                                val canonicalRoot = tmpCaptures.canonicalPath + File.separator
                                if (target.canonicalPath.startsWith(canonicalRoot)) {
                                    target.parentFile?.mkdirs()
                                    target.outputStream().use { zip.copyTo(it) }
                                }
                            }
                        }
                    }
                    zip.closeEntry()
                }
            }
            if (!tmpDb.exists() || tmpDb.length() <= 0L) return false
            val repo = App.instance.repo
            if (!repo.replaceDatabase(tmpDb)) return false
            // Restore the captures folder as a mirror of the backup.
            val capturesDir = repo.capturesDir()
            capturesDir.listFiles()?.forEach { it.deleteRecursively() }
            tmpCaptures.walkTopDown().filter { it.isFile }.forEach { f ->
                val rel = f.relativeTo(tmpCaptures).invariantSeparatorsPath
                val target = File(capturesDir, rel)
                target.parentFile?.mkdirs()
                f.copyTo(target, overwrite = true)
            }
            if (tmpConfig.exists()) {
                val config = JSONObject(tmpConfig.readText(Charsets.UTF_8))
                val types = config.optJSONObject("types")
                config.optJSONObject("settings")?.let {
                    restorePrefs(App.instance.settings.prefs, it, types?.optJSONObject("settings"))
                }
                config.optJSONObject("cloud")?.let {
                    restorePrefs(App.instance.cloud.prefs, it, types?.optJSONObject("cloud"))
                }
            }
            repo.notifyDataChanged()
            return true
        } catch (_: Exception) {
            return false
        } finally {
            tmp.deleteRecursively()
        }
    }

    private fun prefsToJson(prefs: SharedPreferences): JSONObject {
        val o = JSONObject()
        for ((key, value) in prefs.all) {
            when (value) {
                null -> {}
                is Boolean -> o.put(key, value)
                is Int -> o.put(key, value)
                is Long -> o.put(key, value)
                is Float -> o.put(key, value.toDouble())
                is String -> o.put(key, value)
                is Set<*> -> o.put(key, JSONArray().also { a -> value.filterIsInstance<String>().forEach { a.put(it) } })
                else -> o.put(key, value.toString())
            }
        }
        return o
    }

    private fun typesToJson(prefs: SharedPreferences): JSONObject {
        val o = JSONObject()
        for ((key, value) in prefs.all) {
            val type = when (value) {
                is Int -> "int"
                is Long -> "long"
                is Float -> "float"
                is Boolean -> "boolean"
                is String -> "string"
                is Set<*> -> "stringSet"
                else -> null
            }
            if (type != null) o.put(key, type)
        }
        return o
    }

    private fun restorePrefs(prefs: SharedPreferences, values: JSONObject, types: JSONObject?) {
        val editor = prefs.edit().clear()
        val keys = values.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = values.opt(key) ?: continue
            val type = types?.optString(key).orEmpty().ifBlank {
                when (value) {
                    is Boolean -> "boolean"
                    is String -> "string"
                    is JSONArray -> "stringSet"
                    is Number -> if (key == "calendar_id") "long" else "int"
                    else -> "string"
                }
            }
            when {
                type == "boolean" && value is Boolean -> editor.putBoolean(key, value)
                type == "int" -> editor.putInt(key, (value as? Number)?.toInt() ?: value.toString().toIntOrNull() ?: 0)
                type == "long" -> editor.putLong(key, (value as? Number)?.toLong() ?: value.toString().toLongOrNull() ?: 0L)
                type == "float" -> editor.putFloat(key, (value as? Number)?.toFloat() ?: value.toString().toFloatOrNull() ?: 0f)
                type == "stringSet" && value is JSONArray -> {
                    val set = HashSet<String>()
                    for (i in 0 until value.length()) value.optString(i).takeIf { it.isNotEmpty() }?.let { set += it }
                    editor.putStringSet(key, set)
                }
                else -> editor.putString(key, if (value == JSONObject.NULL) "" else value.toString())
            }
        }
        editor.commit()
    }
}
