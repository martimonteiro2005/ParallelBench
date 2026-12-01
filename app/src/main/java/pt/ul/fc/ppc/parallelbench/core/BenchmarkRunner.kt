package pt.ul.fc.ppc.parallelbench.core

import java.io.File
import java.io.PrintWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Random
import java.util.TimeZone

/** Leituras do ambiente que só existem no Android (temperatura, estado térmico). */
interface EnvProbe {
    /** Temperatura da bateria em ºC, ou null se não disponível. */
    fun batteryTempC(): Double? = null
    /** PowerManager.getCurrentThermalStatus(), ou null. */
    fun thermalStatus(): Int? = null
    /** Força recolha de lixo antes de medir (fora do intervalo medido). */
    fun gc() { Runtime.getRuntime().gc() }
}

object NoEnvProbe : EnvProbe

data class BenchConfig(
    val approaches: List<Approach>,
    val workerLevels: List<Int>,          // ex.: 1, 2, 4, 8, 9
    val repetitions: Int,                 // execuções medidas por célula
    val warmupRuns: Int,                  // execuções de aquecimento por célula (registadas como warmup)
    val pauseMs: Long,                    // pausa entre execuções (arrefecimento)
    val seed: Long,                       // seed da aleatorização da ordem
    val gcBeforeRun: Boolean = true,
)

/** Uma célula da matriz experimental: carga x abordagem x trabalhadores. */
data class Cell(val approach: Approach, val workers: Int)

/**
 * Orquestra as experiências e grava UMA linha CSV por execução do lote.
 *
 * Desenho:
 *  - As cargas correm em blocos (uma de cada vez, por memória); a ordem dos blocos é aleatória.
 *  - Dentro de um bloco, cada ronda executa todas as células uma vez, em ordem aleatória
 *    (seed registada). Assim, deriva térmica/temporal não fica confundida com a abordagem.
 *  - Recursos (grupo de threads) criados e aquecidos para CADA execução, fora da medição.
 *  - Medição: System.nanoTime() imediatamente antes da submissão e depois da conclusão de todos.
 *  - Validação, limpeza e escrita do CSV ficam fora da medição.
 */
class BenchmarkRunner(
    private val config: BenchConfig,
    private val probe: EnvProbe = NoEnvProbe,
    private val log: (String) -> Unit = {},
    private val shouldStop: () -> Boolean = { false },
) {
    companion object {
        val CSV_HEADER = listOf(
            "experiment_id", "timestamp_utc", "phase", "block", "round", "order_in_round", "global_order",
            "workload", "workload_kind", "approach", "workers", "item_count", "item_desc", "total_input_bytes",
            "elapsed_ns", "elapsed_ms", "items_per_s", "mib_per_s", "valid", "validation_detail", "error",
            "battery_temp_c_before", "battery_temp_c_after", "thermal_status_before", "thermal_status_after",
            "heap_used_mib_before",
        ).joinToString(",")
    }

    fun cellsFor(): List<Cell> {
        val cells = ArrayList<Cell>()
        if (Approach.SEQUENTIAL in config.approaches) cells += Cell(Approach.SEQUENTIAL, 1)
        for (a in config.approaches) if (a != Approach.SEQUENTIAL) for (n in config.workerLevels) cells += Cell(a, n)
        return cells
    }

    /** Corre todas as cargas e grava em [csvFile]. Devolve o número de linhas medidas. */
    fun run(experimentId: String, workloads: List<() -> Workload>, csvFile: File): Int {
        val rnd = Random(config.seed)
        val cells = cellsFor()
        val blockOrder = workloads.indices.shuffled(rnd)
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        var global = 0
        var measured = 0
        val newFile = !csvFile.exists() || csvFile.length() == 0L
        PrintWriter(java.io.FileOutputStream(csvFile, true).bufferedWriter()).use { out ->
            if (newFile) out.println(CSV_HEADER)
            for ((b, wIdx) in blockOrder.withIndex()) {
                if (shouldStop()) break
                val wl = workloads[wIdx]()
                log("[bloco ${b + 1}/${blockOrder.size}] a preparar ${wl.id} (${wl.itemCount} itens, ${wl.itemDesc})...")
                wl.prepare()
                try {
                    val totalRounds = config.warmupRuns + config.repetitions
                    for (round in 0 until totalRounds) {
                        if (shouldStop()) break
                        val phase = if (round < config.warmupRuns) "warmup" else "measure"
                        val order = cells.shuffled(rnd)
                        for ((k, cell) in order.withIndex()) {
                            if (shouldStop()) break
                            global++
                            val row = runOne(wl, cell)
                            out.println(
                                listOf(
                                    experimentId, iso.format(Date()), phase, b, round, k, global,
                                    wl.id, wl.kind, cell.approach.label, cell.workers, wl.itemCount, wl.itemDesc,
                                    wl.totalInputBytes, row.elapsedNs, "%.3f".format(Locale.US, row.elapsedNs / 1e6),
                                    "%.4f".format(Locale.US, row.itemsPerS), "%.4f".format(Locale.US, row.mibPerS),
                                    row.valid, csv(row.detail), csv(row.error ?: ""),
                                    row.tempBefore ?: "", row.tempAfter ?: "", row.thermalBefore ?: "",
                                    row.thermalAfter ?: "", "%.1f".format(Locale.US, row.heapUsedMib),
                                ).joinToString(","),
                            )
                            out.flush()
                            if (phase == "measure") measured++
                            log(
                                "  $phase r$round ${wl.id} ${cell.approach.label} n=${cell.workers}: " +
                                    "%.1f ms %s".format(Locale.US, row.elapsedNs / 1e6, if (row.valid) "OK" else "FALHOU ${row.detail} ${row.error ?: ""}"),
                            )
                            if (config.pauseMs > 0) Thread.sleep(config.pauseMs)
                        }
                    }
                } finally {
                    wl.release()
                }
            }
        }
        return measured
    }

    private class RowResult(
        val elapsedNs: Long, val itemsPerS: Double, val mibPerS: Double, val valid: Boolean,
        val detail: String, val error: String?, val tempBefore: Double?, val tempAfter: Double?,
        val thermalBefore: Int?, val thermalAfter: Int?, val heapUsedMib: Double,
    )

    private fun runOne(wl: Workload, cell: Cell): RowResult {
        // ---------- fora da medição ----------
        wl.prepareRun()
        val strategy = ExecutionStrategy.create(cell.approach, cell.workers)
        var elapsed = -1L
        var error: String? = null
        val tBefore = probe.batteryTempC()
        val thBefore = probe.thermalStatus()
        try {
            strategy.warmUp()
            if (config.gcBeforeRun) probe.gc()
            val rt = Runtime.getRuntime()
            val heapBefore = (rt.totalMemory() - rt.freeMemory()) / (1024.0 * 1024.0)
            // ---------- medição ----------
            val t0 = System.nanoTime()
            strategy.runBatch(wl.itemCount, wl.pipeline)
            val t1 = System.nanoTime()
            // ---------- fora da medição ----------
            elapsed = t1 - t0
            strategy.close()
            val v = wl.validate()
            wl.cleanupRun()
            val secs = elapsed / 1e9
            return RowResult(
                elapsed, wl.itemCount / secs, wl.totalInputBytes / (1024.0 * 1024.0) / secs, v.ok, v.detail, null,
                tBefore, probe.batteryTempC(), thBefore, probe.thermalStatus(), heapBefore,
            )
        } catch (t: Throwable) {
            error = "${t.javaClass.simpleName}: ${t.message}"
            try { strategy.close() } catch (_: Throwable) {}
            try { wl.cleanupRun() } catch (_: Throwable) {}
            return RowResult(elapsed, 0.0, 0.0, false, "erro", error, tBefore, probe.batteryTempC(), thBefore, probe.thermalStatus(), 0.0)
        }
    }

    private fun csv(s: String): String =
        if (s.contains(',') || s.contains('"') || s.contains('\n')) "\"" + s.replace("\"", "\"\"") + "\"" else s
}
