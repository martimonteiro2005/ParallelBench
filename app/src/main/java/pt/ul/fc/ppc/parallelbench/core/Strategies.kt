package pt.ul.fc.ppc.parallelbench.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Estratégia de execução de um lote. Só [runBatch] é medido.
 *
 * Distinção importante (pedida na avaliação do plano):
 *  - "workers" em B e C = número EXATO de threads do grupo próprio.
 *  - "workers" em D     = limite de paralelismo de uma VISTA (limitedParallelism),
 *                         que reutiliza threads de Dispatchers.Default/IO; não cria
 *                         um grupo privado nem garante n execuções simultâneas.
 *  - Itens em curso: em B e C nunca passam de n (cada thread executa um item até ao fim);
 *    em D são limitados a n explicitamente por n corrotinas trabalhadoras.
 */
interface ExecutionStrategy : AutoCloseable {
    val approach: Approach
    val workers: Int

    /** Criar threads e aquecê-las. Fora da medição. */
    fun warmUp()

    /** Executar os itens 0 until [items] e só regressar quando TODOS terminarem. Medido. */
    fun runBatch(items: Int, pipeline: List<Stage>)

    override fun close() {}

    companion object {
        fun create(approach: Approach, workers: Int): ExecutionStrategy = when (approach) {
            Approach.SEQUENTIAL -> SequentialStrategy()
            Approach.EXECUTOR -> ExecutorStrategy(workers)
            Approach.COROUTINES_OWN_POOL -> CoroutinePoolStrategy(workers)
            Approach.COROUTINES_DISPATCHERS -> DispatchersStrategy(workers)
        }
    }
}

/** Pequena tarefa de aquecimento (~0,5 ms de CPU), igual para todas as abordagens. */
internal fun warmupSpin(): Long {
    var x = 0L
    val end = System.nanoTime() + 500_000
    while (System.nanoTime() < end) x += x * 31 + 7
    return x
}

/** Grupo fixo de n threads, todas já iniciadas (prestartAllCoreThreads). */
internal fun newFixedPool(n: Int, prefix: String): ThreadPoolExecutor {
    val counter = AtomicInteger()
    val factory = ThreadFactory { r -> Thread(r, "$prefix-${counter.incrementAndGet()}") }
    return ThreadPoolExecutor(n, n, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue(), factory).apply {
        prestartAllCoreThreads()
    }
}

// A ---------------------------------------------------------------------------
class SequentialStrategy : ExecutionStrategy {
    override val approach = Approach.SEQUENTIAL
    override val workers = 1
    override fun warmUp() { repeat(2) { warmupSpin() } }
    override fun runBatch(items: Int, pipeline: List<Stage>) {
        for (i in 0 until items) runItemInline(i, pipeline)
    }
}

// B ---------------------------------------------------------------------------
class ExecutorStrategy(override val workers: Int) : ExecutionStrategy {
    override val approach = Approach.EXECUTOR
    private val pool = newFixedPool(workers, "exec")

    override fun warmUp() {
        (0 until 2 * workers).map { pool.submit<Long> { warmupSpin() } }.forEach { it.get() }
    }

    override fun runBatch(items: Int, pipeline: List<Stage>) {
        val futures = ArrayList<Future<*>>(items)
        for (i in 0 until items) futures += pool.submit { runItemInline(i, pipeline) }
        for (f in futures) f.get() // propaga exceções de qualquer tarefa
    }

    override fun close() {
        pool.shutdown()
        pool.awaitTermination(10, TimeUnit.SECONDS)
    }
}

// C ---------------------------------------------------------------------------
class CoroutinePoolStrategy(override val workers: Int) : ExecutionStrategy {
    override val approach = Approach.COROUTINES_OWN_POOL
    private val pool = newFixedPool(workers, "coro")
    private val dispatcher: ExecutorCoroutineDispatcher = pool.asCoroutineDispatcher()

    override fun warmUp() = runBlocking {
        (0 until 2 * workers).map { launch(dispatcher) { warmupSpin() } }.joinAll()
    }

    /** Uma corrotina por item (como B tem uma tarefa por item); o I/O continua bloqueante. */
    override fun runBatch(items: Int, pipeline: List<Stage>) = runBlocking {
        val jobs = ArrayList<kotlinx.coroutines.Job>(items)
        for (i in 0 until items) jobs += launch(dispatcher) { runItemInline(i, pipeline) }
        jobs.joinAll()
    }

    override fun close() {
        dispatcher.close() // fecha o executor subjacente
        pool.awaitTermination(10, TimeUnit.SECONDS)
    }
}

// D ---------------------------------------------------------------------------
@OptIn(ExperimentalCoroutinesApi::class)
class DispatchersStrategy(override val workers: Int) : ExecutionStrategy {
    override val approach = Approach.COROUTINES_DISPATCHERS
    private val cpu: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(workers)
    private val io: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(workers)

    override fun warmUp() = runBlocking {
        val jobs = (0 until 2 * workers).map { launch(cpu) { warmupSpin() } } +
            (0 until 2 * workers).map { launch(io) { warmupSpin() } }
        jobs.joinAll()
    }

    /**
     * n corrotinas trabalhadoras retiram itens de um contador partilhado
     * (limita os itens em curso a n, controlando a memória na carga mista).
     * Cada etapa corre no dispatcher do seu tipo: CPU -> Default, IO -> IO.
     */
    override fun runBatch(items: Int, pipeline: List<Stage>) = runBlocking {
        val next = AtomicInteger(0)
        val jobs = (0 until workers).map {
            launch(cpu) {
                while (true) {
                    val i = next.getAndIncrement()
                    if (i >= items) break
                    var v: Any? = null
                    for (s in pipeline) {
                        val d = if (s.kind == StageKind.CPU) cpu else io
                        val input = v
                        v = withContext(d) { s.fn(i, input) }
                    }
                }
            }
        }
        jobs.joinAll()
    }
}
