package com.nb6rules.obraessentials.gps

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import java.io.File
import kotlin.math.abs

data class RunSummary(val id: String, val name: String, val startMs: Long, val duration: Double, val distance: Double,
                      val topSpeed: Double, val driver: String?, val runType: String?, val hasNotes: Boolean, val samples: Int)

/** Runs saved as iOS-compatible JSON in the app's files folder. */
object RunStore {
    val summaries = mutableStateOf<List<RunSummary>>(emptyList())
    private lateinit var dir: File

    fun init(ctx: Context) {
        if (::dir.isInitialized) return
        dir = File(ctx.filesDir, "SpeedRuns").apply { mkdirs() }
        reload()
    }

    private fun summary(r: SpeedRun): RunSummary {
        val st = RunAnalysis.stats(r)
        return RunSummary(r.id, r.name, r.startMs, st.duration, st.distance, st.topSpeed, r.driver, r.runType, r.notes.isNotBlank(), r.samples.size)
    }

    private val cache = HashMap<String, RunSummary>()

    fun reload() {
        summaries.value = dir.listFiles { f -> f.name.endsWith(".run.json") }.orEmpty().mapNotNull { f ->
            val id = f.name.removeSuffix(".run.json")
            cache[id] ?: runCatching { summary(RunJson.decode(f.readText())) }.getOrNull()?.also { cache[id] = it }
        }.sortedByDescending { it.startMs }
    }

    fun load(id: String): SpeedRun? = runCatching { RunJson.decode(File(dir, "$id.run.json").readText()) }.getOrNull()

    fun save(r: SpeedRun) {
        File(dir, "${r.id}.run.json").writeText(RunJson.encode(r))
        cache.remove(r.id); reload()
    }

    fun delete(ids: Collection<String>) {
        ids.forEach { File(dir, "$it.run.json").delete(); cache.remove(it) }
        reload()
    }

    fun import(data: ByteArray, name: String): String {
        val (runs, problems) = RunImport.fromFile(data, name)
        var added = 0; var dup = 0
        for (r in runs) {
            val known = summaries.value.any { it.id == r.id || (abs(it.startMs - r.startMs) < 1500 && it.samples == r.samples.size) }
            if (known) { dup++; continue }
            File(dir, "${r.id}.run.json").writeText(RunJson.encode(r)); added++
            reload()
        }
        return buildList {
            if (added > 0) add("Imported $added run${if (added == 1) "" else "s"}.")
            if (dup > 0) add("$dup already here, skipped.")
            if (added == 0 && dup == 0 && problems.isEmpty()) add("Nothing to import.")
            addAll(problems.take(6))
        }.joinToString("\n")
    }
}
