#!/usr/bin/env python3
"""
Gera as figuras do relatório (docs/paper) a partir dos CSV em bruto.

Uso (a partir da raiz do repositório):
    python analysis/make_paper_figures.py

Produz:
    docs/paper/fig_phone_speedup.png   Fig. 1: aceleração no Galaxy A32 (corrida principal)
    docs/paper/fig_debug_release.png   Fig. 3: piloto no emulador, debug vs release
    docs/paper/fig_phone_box.png       Fig. 2: distribuição dos tempos com n = 8 (boxplots)
    analysis/debug_vs_release.csv      razão debug/release por carga, abordagem e n

Usa as mesmas funções de analyze.py (load, speedups, boot_ratio_ci).
Os IC por bootstrap usam uma seed fixa, mas podem diferir na última casa decimal
das figuras originais, porque dependem da ordem das reamostragens.
"""
import os
import sys

import numpy as np
import pandas as pd
import matplotlib
import matplotlib.ticker
matplotlib.use("Agg")
import matplotlib.pyplot as plt

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from analyze import load, speedups, boot_ratio_ci  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RAW = os.path.join(ROOT, "results_raw")
PAPER = os.path.join(ROOT, "docs", "paper")
PHONE = os.path.join(RAW, "results_20261201-171701.csv")
EMU_REL = os.path.join(RAW, "results_20261110-173659_release.csv")
EMU_DBG = os.path.join(RAW, "results_20261110-174823_debug.csv")

BLUE, ORANGE, GREEN = "#257de0", "#f47230", "#00b894"
WORKLOADS = [("cpu_blur_512", "(a) CPU"), ("mixed_photo_512", "(b) Mixed"),
             ("io_copy_small", "(c) I/O small files"), ("io_copy_large", "(d) I/O large files")]
APPROACHES = [("executor", "B: executor", BLUE, "o"),
              ("coroutines_pool", "C: coroutines (own pool)", ORANGE, "s"),
              ("coroutines_dispatchers", "D: Dispatchers", GREEN, "^")]
NS = [1, 2, 4, 8, 9]

plt.rcParams.update({"font.family": "DejaVu Sans", "axes.spines.top": False,
                     "axes.spines.right": False})


def fig_phone():
    sp = speedups(load([PHONE]))
    fig, axs = plt.subplots(1, 4, figsize=(10.5, 3.0), sharey=True)
    for ax, (wl, title) in zip(axs, WORKLOADS):
        ax.plot([1, 8], [1, 8], ls="--", color="#c8c8c8", lw=1.2)
        for k, (ap, label, col, m) in enumerate(APPROACHES):
            d = sp[(sp.workload == wl) & (sp.approach == ap)].sort_values("workers")
            x = d.workers + (k - 1) * 0.12
            ax.errorbar(x, d.speedup, yerr=[d.speedup - d.ci_low, d.ci_high - d.speedup],
                        color=col, marker=m, ms=6, lw=2.2, capsize=2.5,
                        markeredgecolor="white", label=label)
        ax.set_title(title, loc="left", fontsize=12)
        ax.set_xticks(NS); ax.set_ylim(0, 8.3)
        ax.set_xlabel("workers (n)")
        ax.grid(axis="y", color="#ececec"); ax.set_axisbelow(True)
    axs[0].text(6.4, 7.1, "linear", color="#a0a0a0", rotation=35, fontsize=9)
    axs[0].set_ylabel("speedup vs. sequential (×)")
    h, l = axs[0].get_legend_handles_labels()
    fig.legend(h, l, loc="upper center", ncol=3, frameon=False, fontsize=10.5)
    fig.tight_layout(rect=(0, 0, 1, 0.89))
    fig.savefig(os.path.join(PAPER, "fig_phone_speedup.png"), dpi=200)
    plt.close(fig)


def debug_vs_release():
    rel, dbg = load([EMU_REL]), load([EMU_DBG])
    rows = []
    for (wl, ap, n), g in rel.groupby(["workload", "approach", "workers"]):
        d = dbg[(dbg.workload == wl) & (dbg.approach == ap) & (dbg.workers == n)].elapsed_ms
        if d.empty:
            continue
        lo, hi = boot_ratio_ci(d, g.elapsed_ms)
        rows.append(dict(workload=wl, approach=ap, n=n, med_debug=d.median(),
                         med_release=g.elapsed_ms.median(),
                         ratio=d.median() / g.elapsed_ms.median(), lo=lo, hi=hi))
    out = pd.DataFrame(rows)
    out.to_csv(os.path.join(ROOT, "analysis", "debug_vs_release.csv"), index=False)
    return rel, dbg, out


def fig_build(rel, dbg, dvr):
    fig, (a, b) = plt.subplots(1, 2, figsize=(5, 2.6), gridspec_kw={"width_ratios": [1, 1.15]})
    seq = dvr[dvr.approach == "sequential"].set_index("workload")
    names = [("cpu_blur_512", "CPU"), ("mixed_photo_512", "Mixed"),
             ("io_copy_small", "I/O\nsmall"), ("io_copy_large", "I/O\nlarge")]
    v = [seq.loc[w, "ratio"] for w, _ in names]
    lo = [seq.loc[w, "lo"] for w, _ in names]; hi = [seq.loc[w, "hi"] for w, _ in names]
    x = np.arange(len(names))
    a.bar(x, v, width=0.6, color=BLUE)
    a.errorbar(x, v, yerr=[np.subtract(v, lo), np.subtract(hi, v)], fmt="none", ecolor="#222", capsize=3)
    for xi, vi, hii in zip(x, v, hi):
        a.text(xi, hii + 0.06, f"{vi:.1f}", ha="center", fontsize=9)
    a.axhline(1, ls="--", color="#888", lw=1)
    a.set_xticks(x); a.set_xticklabels([n for _, n in names], fontsize=8.5)
    a.set_ylim(0, 3); a.set_yticks([0, 1, 2, 3]); a.set_ylabel("debug ÷ release"); a.set_title("(a) Slowdown", fontsize=10.5)
    a.grid(axis="y", color="#ececec"); a.set_axisbelow(True)
    for df, label, col, m, ls in [(rel, "release", BLUE, "o", "-"), (dbg, "debug", ORANGE, "s", "--")]:
        sp = speedups(df)
        d = sp[(sp.workload == "cpu_blur_512") & (sp.approach == "executor")].sort_values("workers")
        b.errorbar(d.workers, d.speedup, yerr=[d.speedup - d.ci_low, d.ci_high - d.speedup],
                   color=col, marker=m, ms=4.5, lw=1.8, ls=ls, capsize=2.5, label=label,
                   markeredgecolor="white")
    b.axvline(6, ls=":", color="#aaa", lw=1)
    b.text(5.85, 0.25, "6 vCPUs", color="#888", fontsize=8, ha="right")
    b.set_xticks(NS); b.set_ylim(0, 6); b.set_xlabel("n"); b.set_ylabel("speedup (×)")
    b.set_title("(b) Speedup (CPU)", fontsize=10.5); b.legend(frameon=False, fontsize=9)
    b.grid(axis="y", color="#ececec"); b.set_axisbelow(True)
    fig.tight_layout()
    fig.savefig(os.path.join(PAPER, "fig_debug_release.png"), dpi=200)
    plt.close(fig)


def fig_box():
    df = load([PHONE])
    df = df[df.workers == 8]
    fig, ax = plt.subplots(figsize=(5.2, 1.9))
    pos, data, cols, ticks = [], [], [], []
    for i, (wl, title) in enumerate(WORKLOADS):
        ref = df[(df.workload == wl) & (df.approach == "executor")].elapsed_ms.median()
        for k, (ap, _, col, _) in enumerate(APPROACHES):
            pos.append(i * 4 + k); cols.append(col)
            data.append(df[(df.workload == wl) & (df.approach == ap)].elapsed_ms / ref)
        ticks.append((i * 4 + 1, title.split(") ")[1]))
    bp = ax.boxplot(data, positions=pos, widths=0.7, patch_artist=True, showfliers=True,
                    medianprops=dict(color="#1a1a1a", lw=1.2),
                    flierprops=dict(marker="o", ms=3, markeredgecolor="#555"))
    ax.set_ylim(0.8, 2.3)
    for box, col in zip(bp["boxes"], cols):
        box.set_facecolor(col); box.set_alpha(0.85); box.set_edgecolor("#333")
    ax.axhline(1, ls="--", color="#888", lw=0.9)
    ax.set_xticks([p for p, _ in ticks]); ax.set_xticklabels([l for _, l in ticks], fontsize=9)
    ax.set_ylabel("time ÷ median of B", fontsize=9.5)
    top = 2.3
    for x, d in zip(pos, data):  # pontos fora da escala: marcados no topo com o valor
        for v in d[d > top]:
            ax.plot(x, top - 0.04, marker="^", ms=4, color="#555")
            ax.text(x + 0.35, top - 0.07, f"{v:.1f}", fontsize=7.5, color="#555")
    ax.set_ylim(0.8, top)
    ax.set_yticks([1, 1.5, 2])
    ax.get_yaxis().set_major_formatter(matplotlib.ticker.FuncFormatter(lambda v, _: f"{v:g}"))
    ax.grid(axis="y", color="#ececec"); ax.set_axisbelow(True)
    from matplotlib.patches import Patch
    ax.legend([Patch(color=c) for _, _, c, _ in APPROACHES], ["B", "C", "D"], ncol=3,
              frameon=False, fontsize=9, loc="upper left", bbox_to_anchor=(0, 1.02))
    fig.tight_layout()
    fig.savefig(os.path.join(PAPER, "fig_phone_box.png"), dpi=200)
    plt.close(fig)


if __name__ == "__main__":
    fig_phone()
    fig_box()
    rel, dbg, dvr = debug_vs_release()
    fig_build(rel, dbg, dvr)
    print("figuras escritas em", PAPER)
