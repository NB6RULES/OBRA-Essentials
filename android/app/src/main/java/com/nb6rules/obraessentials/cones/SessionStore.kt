package com.nb6rules.obraessentials.cones

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class SavedSession(val id: String, val savedAt: Long, val layout: Layout, val progress: Map<Int, Progress>, val settings: Settings) {
    val doneCount get() = progress.values.count { it.status == Status.placed || it.status == Status.accepted }
}

/** Placement sessions, one JSON file each. */
object SessionStore {
    private fun dir(ctx: Context) = File(ctx.filesDir, "ConeSessions").apply { mkdirs() }

    fun layoutJson(l: Layout): JSONObject = JSONObject()
        .put("name", l.name).put("hintA", l.hintA).put("hintB", l.hintB)
        .put("refA", JSONArray().put(l.refA.first).put(l.refA.second))
        .put("refB", JSONArray().put(l.refB.first).put(l.refB.second))
        .put("cones", JSONArray().apply { l.cones.forEach { put(JSONArray().put(it.x).put(it.y).put(it.color.name).put(it.group)) } })

    fun layoutFrom(o: JSONObject): Layout {
        fun pair(k: String) = o.getJSONArray(k).let { it.getDouble(0) to it.getDouble(1) }
        val c = o.getJSONArray("cones")
        return Layout(o.getString("name"), (0 until c.length()).map {
            val r = c.getJSONArray(it); Cone(r.getDouble(0), r.getDouble(1), ConeColor.valueOf(r.getString(2)), r.getString(3))
        }, pair("refA"), pair("refB"), o.getString("hintA"), o.getString("hintB"))
    }

    fun save(ctx: Context, s: SavedSession) {
        val p = JSONObject()
        s.progress.forEach { (i, pr) ->
            val e = JSONObject().put("status", pr.status.name)
            pr.measured?.let { e.put("x", it.x).put("y", it.y) }
            p.put(i.toString(), e)
        }
        val t = s.settings
        val set = JSONObject().put("tolerance", t.toleranceCm).put("chain", t.chain).put("nearest", t.nearest)
            .put("tip", t.tip).put("showAll", t.showAll).put("showGround", t.showGround)
        val o = JSONObject().put("savedAt", s.savedAt).put("layout", layoutJson(s.layout)).put("progress", p).put("settings", set)
        val tmp = File(dir(ctx), "${s.id}.tmp")
        tmp.writeText(o.toString())
        tmp.renameTo(File(dir(ctx), "${s.id}.json"))
    }

    fun load(ctx: Context, id: String): SavedSession? = runCatching {
        val o = JSONObject(File(dir(ctx), "$id.json").readText())
        val p = o.getJSONObject("progress")
        val progress = p.keys().asSequence().associate { k ->
            val e = p.getJSONObject(k)
            k.toInt() to Progress(Status.valueOf(e.getString("status")), measured = if (e.has("x")) P2(e.getDouble("x"), e.getDouble("y")) else null)
        }
        val s = o.getJSONObject("settings")
        SavedSession(id, o.getLong("savedAt"), layoutFrom(o.getJSONObject("layout")), progress,
            Settings(s.getInt("tolerance"), s.getBoolean("chain"), s.getBoolean("nearest"), s.getBoolean("tip"), s.getBoolean("showAll"), s.getBoolean("showGround")))
    }.getOrNull()

    fun list(ctx: Context): List<SavedSession> = dir(ctx).listFiles { f -> f.extension == "json" }
        ?.mapNotNull { load(ctx, it.nameWithoutExtension) }?.sortedByDescending { it.savedAt } ?: emptyList()

    fun delete(ctx: Context, id: String) { File(dir(ctx), "$id.json").delete() }
}
