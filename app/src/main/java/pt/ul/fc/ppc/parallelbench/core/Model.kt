package pt.ul.fc.ppc.parallelbench.core

/**
 * Tipos básicos partilhados por todo o benchmark.
 *
 * Este pacote (core) é Kotlin "puro": não depende de APIs Android, por isso
 * pode ser compilado e testado na JVM do computador (ver SelfCheck).
 */

/** Tipo de carga (independent variable). */
enum class WorkloadKind { CPU, IO, MIXED }

/** Abordagem de execução (independent variable). */
enum class Approach(val label: String) {
    /** A: uma tarefa de cada vez, na thread do benchmark (fora da UI thread). */
    SEQUENTIAL("sequential"),

    /** B: ExecutorService com grupo fixo de n threads; uma tarefa por item. */
    EXECUTOR("executor"),

    /** C: corrotinas sobre um ExecutorService de n threads (asCoroutineDispatcher). */
    COROUTINES_OWN_POOL("coroutines_pool"),

    /** D: corrotinas sobre Dispatchers.Default / Dispatchers.IO com limitedParallelism(n). */
    COROUTINES_DISPATCHERS("coroutines_dispatchers");

    companion object {
        fun fromLabel(s: String): Approach = entries.first { it.label == s }
    }
}

/** Natureza de uma etapa: decide o dispatcher usado na abordagem D. */
enum class StageKind { CPU, IO }

/**
 * Uma etapa do processamento de UM item (imagem ou ficheiro).
 * Recebe o índice do item e o resultado da etapa anterior (null na primeira).
 *
 * Todas as abordagens executam exatamente as mesmas etapas pela mesma ordem;
 * só muda QUEM as executa (que thread / dispatcher).
 */
class Stage(
    val kind: StageKind,
    val name: String,
    val fn: (index: Int, input: Any?) -> Any?,
)

/** Executa todas as etapas de um item na thread atual. */
fun runItemInline(index: Int, pipeline: List<Stage>) {
    var v: Any? = null
    for (s in pipeline) v = s.fn(index, v)
}

/** Imagem ARGB_8888 em memória (um Int por píxel). */
class Image(val width: Int, val height: Int, val argb: IntArray) {
    init {
        require(argb.size == width * height) { "argb.size != width*height" }
    }
}

/** Codificação/descodificação de imagens. No Android usa Bitmap; na JVM um formato de teste. */
interface ImageCodec {
    val name: String
    fun decode(bytes: ByteArray): Image
    fun encode(image: Image): ByteArray
}

/** Resultado da validação feita FORA do intervalo medido. */
data class Validation(val ok: Boolean, val detail: String) {
    companion object {
        val OK = Validation(true, "ok")
    }
}
