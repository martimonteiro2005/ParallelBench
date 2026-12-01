package pt.ul.fc.ppc.parallelbench.core

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/**
 * Verificação de correção (piloto de correção), usada:
 *  - pelo botão "Self-check" da app (com o codec Android real);
 *  - pelo teste JUnit (app/src/test), na JVM, com [RawTestCodec].
 *
 * Corre lotes PEQUENOS com todas as abordagens e vários números de trabalhadores
 * e confirma que o resultado é idêntico à referência sequencial.
 */
object SelfCheck {

    fun run(baseDir: File, codec: ImageCodec, log: (String) -> Unit = {}): Boolean {
        var allOk = true
        fun check(name: String, ok: Boolean, detail: String = "") {
            log((if (ok) "OK    " else "FALHA ") + name + if (detail.isNotEmpty()) " ($detail)" else "")
            if (!ok) allOk = false
        }

        // 1) Propriedades básicas do filtro
        val flat = Image(7, 5, IntArray(35) { 0xFF336699.toInt() })
        check("blur: imagem constante mantém-se", GaussianBlur.apply(flat).argb.all { it == 0xFF336699.toInt() })
        val imp = IntArray(81) { 0xFF000000.toInt() }.also { it[40] = 0xFF000000.toInt() or (255 shl 16) }
        val outImp = GaussianBlur.apply(Image(9, 9, imp)).argb
        val centre = (outImp[40] shr 16) and 0xFF
        check("blur: impulso central -> peso 36/256", centre == (255 * 36 + 128) / 256, "valor=$centre")
        val big = DataGen.syntheticImage(33, 17, 1)
        val a = GaussianBlur.apply(big).argb
        val b = GaussianBlur.apply(big).argb
        check("blur: determinístico", a.contentEquals(b))
        val slowBig = GaussianBlur.applySlowReference(big)
        check("blur = implementação independente", a.contentEquals(slowBig), GaussianBlur.describeDiff(big.width, a, slowBig))

        // Estabilidade ao longo do tempo: a MESMA thread aplica o filtro 400 vezes.
        // Se o resultado mudar a meio, a causa é a compilação JIT/AOT e não a concorrência.
        val img48 = DataGen.syntheticImage(48, 48, 5)
        val slow48 = GaussianBlur.applySlowReference(img48)
        val dst48 = IntArray(48 * 48)
        var firstBad = -1; var bad = 0; var badDesc = ""
        for (it in 0 until 400) {
            GaussianBlur.apply(img48, dst48)
            if (!dst48.contentEquals(slow48)) {
                bad++
                if (firstBad < 0) { firstBad = it; badDesc = GaussianBlur.describeDiff(48, dst48, slow48) }
            }
        }
        // Estabilidade das impressões digitais usadas na validação (mesma thread, 400 vezes).
        val crc0 = DataGen.crc32(slow48); var crcBad = -1
        val h0 = DataGen.hashInts(slow48); var hBad = -1
        for (it in 0 until 400) {
            if (crcBad < 0 && DataGen.crc32(slow48) != crc0) crcBad = it
            if (hBad < 0 && DataGen.hashInts(slow48) != h0) hBad = it
        }
        val crcInfo = if (crcBad < 0) "estável" else "MUDOU na repetição $crcBad (não usado na validação)"
        log("INFO  CRC32 (java.util.zip) sobre IntArray: $crcInfo")
        check("hash de validação (FNV-1a) estável em 400 repetições", hBad < 0, if (hBad < 0) "" else "mudou na repetição $hBad")
        check(
            "blur estável em 400 repetições na mesma thread", bad == 0,
            if (bad == 0) "" else "falhou em $bad/400, a partir da iteração $firstBad: $badDesc",
        )

        // 2) Todas as abordagens produzem o mesmo resultado que a referência
        val dir = File(baseDir, "selfcheck").apply { deleteRecursively(); mkdirs() }
        val workloads: List<() -> Workload> = listOf(
            { CpuBlurWorkload(count = 13, size = 48) },
            { IoCopyWorkload(dir, "t_small", count = 17, fileSize = 10_000L, bufferSize = 4096) },
            { IoCopyWorkload(dir, "t_large", count = 11, fileSize = 300_001L, bufferSize = 4096) },
            { MixedPhotoWorkload(dir, codec, count = 12, size = 40) },
        )
        val levels = listOf(1, 2, 3, 8, 9)
        for (mk in workloads) {
            val wl = mk()
            wl.prepare()
            for (approach in Approach.entries) {
                val ns = if (approach == Approach.SEQUENTIAL) listOf(1) else levels
                for (n in ns) {
                    wl.prepareRun()
                    val s = ExecutionStrategy.create(approach, n)
                    try {
                        s.warmUp()
                        s.runBatch(wl.itemCount, wl.pipeline)
                    } catch (t: Throwable) {
                        check("${wl.id} ${approach.label} n=$n", false, t.toString()); continue
                    } finally {
                        s.close()
                    }
                    val v = wl.validate()
                    check("${wl.id} ${approach.label} n=$n", v.ok, v.detail)
                    wl.cleanupRun()
                }
            }
            wl.release()
        }

        // 3) Paralelismo observado: com n=4 trabalhadores, quantas tarefas em simultâneo?
        for (approach in listOf(Approach.EXECUTOR, Approach.COROUTINES_OWN_POOL, Approach.COROUTINES_DISPATCHERS)) {
            val maxSeen = observedConcurrency(approach, 4)
            check("concorrência máxima ${approach.label} n=4 <= 4", maxSeen in 1..4, "observado=$maxSeen")
        }
        dir.deleteRecursively()
        log(if (allOk) "SELF-CHECK: TUDO OK" else "SELF-CHECK: HÁ FALHAS")
        return allOk
    }

    /** Conta o máximo de itens em execução simultânea (sanidade do controlo de paralelismo). */
    fun observedConcurrency(approach: Approach, n: Int): Int {
        val current = java.util.concurrent.atomic.AtomicInteger()
        val max = java.util.concurrent.atomic.AtomicInteger()
        val stage = Stage(StageKind.CPU, "probe") { _, _ ->
            val c = current.incrementAndGet()
            max.accumulateAndGet(c) { x, y -> maxOf(x, y) }
            Thread.sleep(5)
            current.decrementAndGet(); null
        }
        val s = ExecutionStrategy.create(approach, n)
        try { s.warmUp(); s.runBatch(40, listOf(stage)) } finally { s.close() }
        return max.get()
    }
}

/** Codec simples e sem perdas, só para testes na JVM (sem Android). */
object RawTestCodec : ImageCodec {
    override val name = "raw"
    override fun decode(bytes: ByteArray): Image {
        val ins = DataInputStream(bytes.inputStream())
        val w = ins.readInt(); val h = ins.readInt()
        return Image(w, h, IntArray(w * h) { ins.readInt() })
    }
    override fun encode(image: Image): ByteArray {
        val bos = ByteArrayOutputStream(8 + image.argb.size * 4)
        DataOutputStream(bos).apply {
            writeInt(image.width); writeInt(image.height); image.argb.forEach { writeInt(it) }; flush()
        }
        return bos.toByteArray()
    }
}
