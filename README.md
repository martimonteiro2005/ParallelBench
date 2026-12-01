# ParallelBench — Parallelism in Android with Kotlin: CPU, I/O and Mixed Workloads

App Android (Kotlin) usada como instrumento experimental do projeto de PPC 2026/27.

## Estrutura

| Caminho | Conteúdo |
|---|---|
| `app/src/main/java/.../core/` | Núcleo em Kotlin puro (sem Android): cargas, abordagens, medição, CSV, self-check |
| `core/GaussianBlur.kt` | Filtro gaussiano 5×5, inteiro, margens *clamp*, igual para todas as abordagens |
| `core/Workloads.kt` | A) CPU: filtro em memória · B) I/O: cópia por blocos (buffer 64 KiB) · C) Mista: ler→descodificar→filtrar→codificar→gravar |
| `core/Strategies.kt` | A) sequencial · B) `ExecutorService` fixo · C) corrotinas sobre grupo próprio (`asCoroutineDispatcher`) · D) `Dispatchers.Default/IO.limitedParallelism(n)` |
| `core/BenchmarkRunner.kt` | Protocolo de medição, ordem aleatória por rondas, uma linha CSV por execução |
| `core/SelfCheck.kt` | Verificação de correção de todas as abordagens contra a referência sequencial |
| `MainActivity.kt`, `AndroidSupport.kt` | Interface, codec JPEG (Bitmap), temperatura/estado térmico, metadados |
| `app/src/test/.../SelfCheckTest.kt` | O self-check em JUnit, corre na JVM do PC |
| `analysis/analyze.py` | Medianas, aceleração com IC 95% bootstrap, H1/H2 (Mann-Whitney, Cliff's δ, Holm), gráficos |

## Como correr

1. Abrir a pasta `ParallelBench` no Android Studio e esperar pela sincronização do Gradle.
2. **Correção**: botão *Self-check* na app (ou `SelfCheckTest` → Run).
3. **Piloto**: *Valores piloto* → *Correr*.
4. **Medições finais**: *Build → Select Build Variant → release* (não debuggable), *Valores finais*, *Correr*.
   Sem depurador ligado, sem outras apps, ecrã ligado, cabo/bateria registados.

Resultados (CSV + metadados) ficam em
`/sdcard/Android/data/pt.ul.fc.ppc.parallelbench/files/results/`. Para copiar para o PC:

```
adb pull /sdcard/Android/data/pt.ul.fc.ppc.parallelbench/files/results/ results_raw/
python analysis/analyze.py results_raw/results_*.csv --out analysis/out
```

(No Android Studio também dá: *View → Tool Windows → Device Explorer*.)

## Dados e documentos já incluídos

| Caminho | Conteúdo |
|---|---|
| `results_raw/results_20261109-190402.csv` | Primeiro piloto no emulador (build debug, 3 repetições) |
| `results_raw/results_20261110-173659_release.csv` | Emulador, build release, 10 repetições, 4 cargas |
| `results_raw/results_20261110-174823_debug.csv` | Emulador, build debug, mesma configuração (comparação debug vs release) |
| `results_raw/results_20261110-173501_release_partial.csv` | Corrida release interrompida (excluída da análise) |
| `analysis/out_*` | Tabelas e gráficos gerados pelo `analyze.py` para cada corrida |
| `analysis/debug_vs_release.csv` | Razão debug/release por carga, abordagem e n |
| `docs/checkin/` | Progress check-in (LaTeX, template ACM) |

## O que é medido

`System.nanoTime()` imediatamente antes da submissão do lote até à conclusão de todos os itens.
Fora do intervalo: geração de dados, criação/aquecimento das threads, GC forçado, validação, limpeza, escrita do CSV.

## Uso de ferramentas de IA

O código base foi gerado com a ajuda do Claude (Anthropic) e revisto pelo autor.
