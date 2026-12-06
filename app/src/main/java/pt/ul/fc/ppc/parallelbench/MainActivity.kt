package pt.ul.fc.ppc.parallelbench

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import pt.ul.fc.ppc.parallelbench.core.Approach
import pt.ul.fc.ppc.parallelbench.core.BenchConfig
import pt.ul.fc.ppc.parallelbench.core.BenchmarkRunner
import pt.ul.fc.ppc.parallelbench.core.CpuBlurWorkload
import pt.ul.fc.ppc.parallelbench.core.IoCopyWorkload
import pt.ul.fc.ppc.parallelbench.core.MixedPhotoWorkload
import pt.ul.fc.ppc.parallelbench.core.SelfCheck
import pt.ul.fc.ppc.parallelbench.core.Workload
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ecrã único da app. Interface simples (Views criadas em código) — a app é só o
 * instrumento da experiência. Todo o trabalho corre numa thread "bench-driver",
 * nunca na thread principal da interface.
 */
class MainActivity : Activity() {

    private lateinit var logView: TextView
    private lateinit var scroll: ScrollView
    private val logLines = ArrayDeque<String>()
    private val running = AtomicBoolean(false)
    private val stopRequested = AtomicBoolean(false)

    // Cargas
    private lateinit var cbCpu512: CheckBox
    private lateinit var cbIoSmall: CheckBox
    private lateinit var cbIoLarge: CheckBox
    private lateinit var cbMixed512: CheckBox

    // Abordagens
    private val approachBoxes = LinkedHashMap<Approach, CheckBox>()

    // Parâmetros
    private lateinit var etWorkers: EditText
    private lateinit var etImages: EditText
    private lateinit var etSmallCount: EditText
    private lateinit var etSmallKiB: EditText
    private lateinit var etLargeCount: EditText
    private lateinit var etLargeMiB: EditText
    private lateinit var etReps: EditText
    private lateinit var etWarmups: EditText
    private lateinit var etPause: EditText
    private lateinit var etSeed: EditText

    private val buttons = ArrayList<Button>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = dp(12)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }

        root.addView(TextView(this).apply { text = "ParallelBench — PPC"; textSize = 22f; setTypeface(typeface, Typeface.BOLD) })
        root.addView(TextView(this).apply {
            val dbg = DeviceInfo.isDebuggable(this@MainActivity)
            text = "Núcleos: ${Runtime.getRuntime().availableProcessors()}  ·  heap máx: " +
                "${Runtime.getRuntime().maxMemory() / (1024 * 1024)} MiB  ·  " +
                (if (DeviceInfo.isProbablyEmulator()) "EMULADOR" else "dispositivo físico") +
                if (dbg) "\nATENÇÃO: build debuggable — para medições finais usa a variante 'release'." else "\nBuild release (não debuggable)."
            if (dbg) setTextColor(Color.rgb(200, 60, 0))
        })

        root.addView(header("Cargas"))
        cbCpu512 = check(root, "CPU: filtro 5x5, 512x512", true)
        cbIoSmall = check(root, "I/O: cópia, muitos ficheiros pequenos", true)
        cbIoLarge = check(root, "I/O: cópia, poucos ficheiros grandes", true)
        cbMixed512 = check(root, "Mista: ler→descodificar→filtrar→codificar→gravar, 512", true)

        root.addView(header("Abordagens"))
        approachBoxes[Approach.SEQUENTIAL] = check(root, "A: sequencial (referência)", true)
        approachBoxes[Approach.EXECUTOR] = check(root, "B: ExecutorService (grupo fixo)", true)
        approachBoxes[Approach.COROUTINES_OWN_POOL] = check(root, "C: corrotinas sobre grupo próprio", true)
        approachBoxes[Approach.COROUTINES_DISPATCHERS] = check(root, "D: Dispatchers.Default/IO + limitedParallelism", true)

        root.addView(header("Parâmetros"))
        etWorkers = field(root, "Trabalhadores (lista)", "1,2,4,8,9", text = true)
        etImages = field(root, "Imagens por lote (CPU e mista)", "32")
        etSmallCount = field(root, "I/O pequenos: nº de ficheiros", "1024")
        etSmallKiB = field(root, "I/O pequenos: tamanho (KiB)", "64")
        etLargeCount = field(root, "I/O grandes: nº de ficheiros", "16")
        etLargeMiB = field(root, "I/O grandes: tamanho (MiB)", "4")
        etReps = field(root, "Repetições medidas por célula", "3")
        etWarmups = field(root, "Rondas de aquecimento", "1")
        etPause = field(root, "Pausa entre execuções (ms)", "500")
        etSeed = field(root, "Seed da ordem aleatória", "2026")

        root.addView(row(button("Valores piloto") { pilotValues() }, button("Valores finais") { finalValues() }))
        // "Parar" não entra em [buttons]: tem de continuar ativo durante a corrida.
        val stop = Button(this).apply {
            text = "Parar"; setOnClickListener { stopRequested.set(true); log("Paragem pedida (termina a execução atual)...") }
        }
        root.addView(row(button("Self-check") { startSelfCheck() }, button("Correr") { startBenchmark() }, stop))

        logView = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 11f; setTextIsSelectable(true) }
        root.addView(header("Registo"))
        root.addView(logView)

        scroll = ScrollView(this).apply { addView(root) }
        setContentView(scroll)
        log("Resultados em: ${resultsDir().absolutePath}")
        pilotValues()
    }

    // ---------------------------------------------------------------- ações

    private fun pilotValues() = preset("PILOTO: lotes pequenos, 3 repetições", 16, 256, 1, 3, 1, 300)

    private fun finalValues() = preset("FINAIS (protocolo do relatório)", 32, 1024, 4, 10, 3, 2000)

    /** Preenche os campos dos parâmetros (ficheiros pequenos de 64 KiB e 16 ficheiros grandes em ambos). */
    private fun preset(name: String, images: Int, small: Int, largeMiB: Int, reps: Int, warmups: Int, pause: Int) {
        listOf(etImages to images, etSmallCount to small, etSmallKiB to 64, etLargeCount to 16, etLargeMiB to largeMiB,
            etReps to reps, etWarmups to warmups, etPause to pause).forEach { (et, v) -> et.setText(v.toString()) }
        log("Valores $name.")
    }

    private fun startSelfCheck() {
        if (!running.compareAndSet(false, true)) return
        inBackground {
            try {
                val id = newId()
                val out = File(resultsDir(), "selfcheck_$id.txt")
                val lines = ArrayList<String>()
                lines += DeviceInfo.collect(this, linkedMapOf("selfcheck_id" to id)).trimEnd()
                lines += "----"
                val ok = SelfCheck.run(filesDir, AndroidImageCodec()) { log(it); lines += it }
                out.writeText(lines.joinToString("\n") + "\n")
                log(if (ok) "Self-check concluído sem falhas." else "Self-check com FALHAS — ver acima.")
                log("Registo guardado em: ${out.absolutePath}")
            } catch (t: Throwable) {
                log("Erro no self-check: $t")
            }
        }
    }

    private fun startBenchmark() {
        if (!running.compareAndSet(false, true)) return
        val cfg: BenchConfig
        val workloads: List<() -> Workload>
        try {
            val levels = etWorkers.text.toString().split(',', ' ', ';').filter { it.isNotBlank() }.map { it.trim().toInt() }
            require(levels.isNotEmpty() && levels.all { it >= 1 }) { "lista de trabalhadores inválida" }
            val approaches = approachBoxes.filter { it.value.isChecked }.keys.toList()
            require(approaches.isNotEmpty()) { "escolhe pelo menos uma abordagem" }
            cfg = BenchConfig(approaches, levels, repetitions = etReps.int(), warmupRuns = etWarmups.int(),
                pauseMs = etPause.int().toLong(), seed = etSeed.int().toLong())
            workloads = buildWorkloads()
            require(workloads.isNotEmpty()) { "escolhe pelo menos uma carga" }
        } catch (e: Exception) {
            log("Parâmetros inválidos: ${e.message}")
            running.set(false)
            return
        }

        stopRequested.set(false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val id = newId()
        val csv = File(resultsDir(), "results_$id.csv")
        val meta = File(resultsDir(), "meta_$id.txt")
        val cells = BenchmarkRunner(cfg).cellsFor().size
        log("Experiência $id: ${workloads.size} cargas × $cells células × (${cfg.warmupRuns}+${cfg.repetitions}) execuções")

        inBackground {
            try {
                val extra = linkedMapOf("experiment_id" to id, "config" to cfg.toString(),
                    "codec" to AndroidImageCodec().name, "io_buffer_bytes" to "65536")
                meta.writeText(DeviceInfo.collect(this, extra))
                val runner = BenchmarkRunner(cfg, AndroidEnvProbe(this), { log(it) }, { stopRequested.get() })
                val n = runner.run(id, workloads, csv)
                log("Concluído: $n execuções medidas.\nCSV: ${csv.absolutePath}\nMetadados: ${meta.absolutePath}")
            } catch (t: Throwable) {
                log("Erro: $t")
            }
        }
    }

    /** Corre [work] na thread "bench-driver" (nunca na thread da interface) e volta a ativar os botões no fim. */
    private fun inBackground(work: () -> Unit) {
        setButtonsEnabled(false)
        Thread({
            try {
                work()
            } finally {
                running.set(false)
                runOnUiThread {
                    setButtonsEnabled(true)
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }, "bench-driver").start()
    }

    private fun newId(): String = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

    private fun buildWorkloads(): List<() -> Workload> {
        val images = etImages.int()
        val base = File(filesDir, "bench").apply { mkdirs() } // armazenamento interno da app
        val list = ArrayList<() -> Workload>()
        if (cbCpu512.isChecked) list += { CpuBlurWorkload(images, 512) }
        if (cbIoSmall.isChecked) list += ioCopy(base, "small", etSmallCount.int(), etSmallKiB.int() * 1024L)
        if (cbIoLarge.isChecked) list += ioCopy(base, "large", etLargeCount.int(), etLargeMiB.int() * 1024L * 1024L)
        if (cbMixed512.isChecked) list += { MixedPhotoWorkload(base, AndroidImageCodec(), images, 512) }
        return list
    }

    private fun ioCopy(base: File, label: String, count: Int, size: Long): () -> Workload =
        { IoCopyWorkload(base, label, count, size) }

    private fun resultsDir(): File =
        (getExternalFilesDir("results") ?: File(filesDir, "results")).apply { mkdirs() }

    // ---------------------------------------------------------------- UI helpers

    private fun log(msg: String) {
        android.util.Log.i("ParallelBench", msg)
        runOnUiThread {
            msg.lines().forEach { logLines.addLast(it) }
            while (logLines.size > 400) logLines.removeFirst()
            logView.text = logLines.joinToString("\n")
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun setButtonsEnabled(enabled: Boolean) = buttons.forEach { it.isEnabled = enabled }

    private fun header(t: String) = TextView(this).apply {
        text = t; textSize = 16f; setTypeface(typeface, Typeface.BOLD); setPadding(0, dp(12), 0, dp(4))
    }

    private fun check(parent: LinearLayout, label: String, checked: Boolean): CheckBox =
        CheckBox(this).apply { text = label; isChecked = checked }.also { parent.addView(it) }

    private fun row(vararg views: View) =
        LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; views.forEach { addView(it) } }

    private fun field(parent: LinearLayout, label: String, value: String, text: Boolean = false): EditText {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(TextView(this).apply { this.text = label }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 2f))
        val et = EditText(this).apply {
            setText(value); inputType = if (text) InputType.TYPE_CLASS_TEXT else InputType.TYPE_CLASS_NUMBER
        }
        row.addView(et, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        parent.addView(row)
        return et
    }

    private fun button(label: String, action: () -> Unit) = Button(this).apply {
        text = label; setOnClickListener { action() }
    }.also { buttons += it }

    private fun EditText.int(): Int = text.toString().trim().toInt()

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
