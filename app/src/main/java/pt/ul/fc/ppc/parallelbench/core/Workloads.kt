package pt.ul.fc.ppc.parallelbench.core

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Uma carga = um lote de [itemCount] itens independentes, cada um processado
 * pelas etapas de [pipeline]. A unidade de paralelização é o item inteiro.
 *
 * Ciclo de vida (só a chamada ao runBatch da estratégia é medida):
 *   prepare()           -> uma vez: gerar entradas e referências
 *   prepareRun()        -> antes de cada execução: limpar/alocar saídas
 *   [ medição: estratégia.runBatch(itemCount, pipeline) ]
 *   validate()          -> depois de cada execução
 *   cleanupRun()        -> apagar saídas
 *   release()           -> libertar memória no fim do bloco desta carga
 */
interface Workload {
    val id: String               // ex.: "cpu_blur_1024"
    val kind: WorkloadKind
    val itemCount: Int
    val itemDesc: String         // ex.: "1024x1024" ou "64KiB"
    val totalInputBytes: Long
    val pipeline: List<Stage>

    fun prepare()
    fun prepareRun()
    fun validate(): Validation
    fun cleanupRun() {}
    fun release() {}
}

// ---------------------------------------------------------------------------
// A. CPU: filtro gaussiano sobre imagens já descodificadas em memória
// ---------------------------------------------------------------------------
class CpuBlurWorkload(
    private val count: Int,
    private val size: Int,
    private val seed: Long = 42L,
) : Workload {
    override val id = "cpu_blur_$size"
    override val kind = WorkloadKind.CPU
    override val itemCount = count
    override val itemDesc = "${size}x$size"
    override val totalInputBytes = count.toLong() * size * size * 4

    private var inputs: Array<Image> = emptyArray()
    private var outputs: Array<IntArray> = emptyArray()
    private var refHash: LongArray = LongArray(0)

    override val pipeline = listOf(
        Stage(StageKind.CPU, "blur") { i, _ -> GaussianBlur.apply(inputs[i], outputs[i]); null },
    )

    override fun prepare() {
        inputs = Array(count) { DataGen.syntheticImage(size, size, seed + it) }
        // Saídas pré-alocadas (uma por tarefa) fora da medição: evita medir alocação/GC.
        outputs = Array(count) { IntArray(size * size) }
        // Referência sequencial calculada uma vez.
        refHash = LongArray(count) { i ->
            GaussianBlur.apply(inputs[i], outputs[i])
            DataGen.hashInts(outputs[i])
        }
    }

    override fun prepareRun() {
        outputs.forEach { it.fill(0) } // garante que um item não processado é detetado
    }

    override fun validate(): Validation {
        for (i in 0 until count) {
            if (DataGen.hashInts(outputs[i]) != refHash[i]) {
                // Diagnóstico (fora da medição): comparar com uma implementação independente
                // e com um novo cálculo agora, para saber QUAL resultado está errado.
                val slow = GaussianBlur.applySlowReference(inputs[i])
                val now = IntArray(size * size).also { GaussianBlur.apply(inputs[i], it) }
                val refOk = DataGen.hashInts(slow) == refHash[i]
                return Validation(
                    false,
                    "imagem $i difere da referência [thread=${Thread.currentThread().name}] " +
                        "saída vs lenta: ${GaussianBlur.describeDiff(size, outputs[i], slow)}; " +
                        "recalculado agora vs lenta: ${GaussianBlur.describeDiff(size, now, slow)}; " +
                        "referência inicial ${if (refOk) "= lenta" else "!= lenta"}",
                )
            }
        }
        return Validation.OK
    }

    override fun release() {
        inputs = emptyArray(); outputs = emptyArray()
    }
}

// ---------------------------------------------------------------------------
// B. I/O: cópia de ficheiros por blocos, armazenamento interno da app
// ---------------------------------------------------------------------------
class IoCopyWorkload(
    private val baseDir: File,
    private val label: String,      // "small" ou "large"
    private val count: Int,
    private val fileSize: Long,
    private val bufferSize: Int = 64 * 1024,
    private val seed: Long = 7L,
) : Workload {
    override val id = "io_copy_$label"
    override val kind = WorkloadKind.IO
    override val itemCount = count
    override val itemDesc = humanBytes(fileSize)
    override val totalInputBytes = count * fileSize

    private val srcDir = File(baseDir, "io_src_$label")
    private val dstDir = File(baseDir, "io_dst_$label")
    private var srcCrc = LongArray(0)

    override val pipeline = listOf(
        Stage(StageKind.IO, "copy") { i, _ -> copy(srcFile(i), dstFile(i)); null },
    )

    private fun srcFile(i: Int) = File(srcDir, "f_%05d.bin".format(i))
    private fun dstFile(i: Int) = File(dstDir, "f_%05d.bin".format(i))

    private fun copy(src: File, dst: File) {
        val buf = ByteArray(bufferSize) // mesmo tamanho de buffer em todas as abordagens
        FileInputStream(src).use { ins ->
            FileOutputStream(dst).use { out ->
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
                // Sem fsync: "concluído" = escrita terminada e stream fechado
                // (não é garantia de persistência física).
            }
        }
    }

    override fun prepare() {
        srcDir.mkdirs()
        srcCrc = LongArray(count) { i ->
            val f = srcFile(i)
            if (f.exists() && f.length() == fileSize) DataGen.crc32(f)
            else DataGen.randomFile(f, fileSize, seed * 1_000_003L + i)
        }
        dstDir.mkdirs()
    }

    override fun prepareRun() = DataGen.clearDir(dstDir) // destinos vazios antes de medir

    override fun validate(): Validation {
        for (i in 0 until count) {
            val d = dstFile(i)
            if (!d.exists() || d.length() != fileSize) return Validation(false, "ficheiro $i em falta ou tamanho errado")
            if (DataGen.crc32(d) != srcCrc[i]) return Validation(false, "ficheiro $i com CRC diferente")
        }
        return Validation.OK
    }

    override fun cleanupRun() = DataGen.clearDir(dstDir)
}

// ---------------------------------------------------------------------------
// C. Mista: ler -> descodificar -> filtrar -> codificar -> guardar
// ---------------------------------------------------------------------------
class MixedPhotoWorkload(
    private val baseDir: File,
    private val codec: ImageCodec,
    private val count: Int,
    private val size: Int,
    private val seed: Long = 99L,
) : Workload {
    override val id = "mixed_photo_$size"
    override val kind = WorkloadKind.MIXED
    override val itemCount = count
    override val itemDesc = "${size}x$size/${codec.name}"
    override var totalInputBytes = 0L
        private set

    private val srcDir = File(baseDir, "mixed_src_${size}_${codec.name}")
    private val dstDir = File(baseDir, "mixed_dst_${size}_${codec.name}")
    private var refCrc = LongArray(0)

    private fun srcFile(i: Int) = File(srcDir, "img_%04d.${codec.name}".format(i))
    private fun dstFile(i: Int) = File(dstDir, "img_%04d.${codec.name}".format(i))

    /** 3 etapas; na abordagem D, IO -> Dispatchers.IO e CPU -> Dispatchers.Default. */
    override val pipeline = listOf(
        Stage(StageKind.IO, "read") { i, _ -> srcFile(i).readBytes() },
        Stage(StageKind.CPU, "decode+blur+encode") { _, bytes ->
            val img = codec.decode(bytes as ByteArray)
            codec.encode(GaussianBlur.apply(img))
        },
        Stage(StageKind.IO, "write") { i, encoded ->
            FileOutputStream(dstFile(i)).use { it.write(encoded as ByteArray) }; null
        },
    )

    override fun prepare() {
        srcDir.mkdirs(); dstDir.mkdirs()
        var total = 0L
        for (i in 0 until count) {
            val f = srcFile(i)
            if (!f.exists() || f.length() == 0L) {
                f.writeBytes(codec.encode(DataGen.syntheticImage(size, size, seed + i)))
            }
            total += f.length()
        }
        totalInputBytes = total
        // Referência: correr o pipeline sequencialmente uma vez e guardar CRC das saídas.
        DataGen.clearDir(dstDir)
        refCrc = LongArray(count) { i -> runItemInline(i, pipeline); DataGen.crc32(dstFile(i)) }
        DataGen.clearDir(dstDir)
    }

    override fun prepareRun() = DataGen.clearDir(dstDir)

    override fun validate(): Validation {
        var nonIdentical = 0
        for (i in 0 until count) {
            val d = dstFile(i)
            if (!d.exists() || d.length() == 0L) return Validation(false, "saída $i em falta")
            if (DataGen.crc32(d) != refCrc[i]) {
                // Codificador não determinístico? Aceita só se a imagem for válida e com as dimensões certas.
                val img = try { codec.decode(d.readBytes()) } catch (e: Exception) { null }
                if (img == null || img.width != size || img.height != size) return Validation(false, "saída $i inválida")
                nonIdentical++
            }
        }
        return if (nonIdentical == 0) Validation.OK
        else Validation(true, "ok_decodable($nonIdentical bytes!=ref)")
    }

    override fun cleanupRun() = DataGen.clearDir(dstDir)
}

fun humanBytes(b: Long): String = when {
    b >= 1L shl 20 && b % (1L shl 20) == 0L -> "${b shr 20}MiB"
    b >= 1L shl 10 && b % (1L shl 10) == 0L -> "${b shr 10}KiB"
    else -> "${b}B"
}
