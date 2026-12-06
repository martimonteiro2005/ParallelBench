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
| `analysis/analyze.py` | Medianas, aceleração com IC 95% bootstrap, H1/H2 (Mann-Whitney, Cliff's δ, Holm), gráficos; aceita vários CSV (sessões juntas) |
| `analysis/make_paper_figures.py` | Figuras do relatório (`docs/paper/fig_*.png`) |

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
| `results_raw/results_20261201-171701.csv` | **Corrida principal** no Galaxy A32 (release, 3 aquecimentos + 10 repetições, 832 execuções) |
| `results_raw/results_20261201-184326.csv` | **Réplica** no Galaxy A32, mesma configuração e seed, em modo de voo |
| `results_raw/meta_*.txt`, `notes_*.txt` | Metadados do dispositivo e notas das condições de cada corrida |
| `results_raw/selfcheck_*.txt` | Registos do self-check feitos no telemóvel antes das corridas |
| `results_raw/results_20261206-111400.csv` | **Segunda réplica**, noutro dia (6 dez., 17–22 °C), mesmo protocolo (`analysis/out_phone_run3/`); as três sessões juntas estão em `analysis/out_phone_pooled3/` |
| `results_raw/results_20261205-211739.csv` | Corrida extra **fora do protocolo** (telemóvel no bolso, 24→35 °C); excluída, referida nas ameaças (`analysis/out_phone_pocket/`) |
| `results_raw/results_20261205-203635_pilotsize.csv` | Corrida exploratória com valores de piloto e 30 repetições (não usada no relatório) |
| `results_raw/results_20261109-190402.csv` | Primeiro piloto no emulador (build debug, 3 repetições) |
| `results_raw/results_20261110-173659_release.csv` | Piloto no emulador, build release, 10 repetições |
| `results_raw/results_20261110-174823_debug.csv` | Piloto no emulador, build debug, mesma configuração (debug vs release) |
| `results_raw/results_20261110-173501_release_partial.csv` | Corrida release interrompida (excluída da análise) |
| `analysis/out_phone/`, `analysis/out_phone_replica/` | Tabelas e gráficos do `analyze.py` para as duas corridas no telemóvel |
| `analysis/out_replica/` | Comparação réplica vs. corrida principal (`compare_runs.py`, reutiliza a leitura do `analyze.py`) |
| `analysis/out_emulator_*`, `analysis/out_pilot_emulator/` | Resultados dos pilotos no emulador |
| `analysis/debug_vs_release.csv` | Razão debug/release por carga, abordagem e n |
| `docs/paper/` | Relatório final (LaTeX + PDF) |
| `docs/checkin/`, `docs/checkin_acm/` | Progress check-in |

## Reproduzir a análise e as figuras do relatório

Requer Python 3 com `numpy`, `pandas`, `scipy` e `matplotlib`. A partir da raiz do repositório:

```
python analysis/analyze.py results_raw/results_20261201-171701.csv --out analysis/out_phone
python analysis/analyze.py results_raw/results_20261201-184326.csv --out analysis/out_phone_replica
python analysis/compare_runs.py results_raw/results_20261201-171701.csv results_raw/results_20261201-184326.csv --out analysis/out_replica
python analysis/analyze.py results_raw/results_20261110-173659_release.csv --out analysis/out_emulator_release
python analysis/analyze.py results_raw/results_20261110-174823_debug.csv --out analysis/out_emulator_debug
python analysis/analyze.py results_raw/results_20261206-111400.csv --out analysis/out_phone_run3
python analysis/analyze.py results_raw/results_20261201-171701.csv results_raw/results_20261201-184326.csv results_raw/results_20261206-111400.csv --out analysis/out_phone_pooled3
python analysis/analyze.py results_raw/results_20261205-211739.csv --out analysis/out_phone_pocket
python analysis/make_paper_figures.py      # Fig. 1–3 do relatório e analysis/debug_vs_release.csv
```

Os IC por bootstrap usam seeds fixas; podem variar na última casa decimal entre versões das bibliotecas.

## O que é medido

`System.nanoTime()` imediatamente antes da submissão do lote até à conclusão de todos os itens.
Fora do intervalo: geração de dados, criação/aquecimento das threads, GC forçado, validação, limpeza, escrita do CSV.

## Uso de ferramentas de IA

O código base foi gerado com a ajuda do Claude (Anthropic) e revisto pelo autor.
