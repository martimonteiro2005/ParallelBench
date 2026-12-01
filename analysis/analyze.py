#!/usr/bin/env python3
"""
Análise dos resultados do ParallelBench.

Uso:
    python analysis/analyze.py results_XXXX.csv [mais.csv ...] --out analysis/out

Produz (em --out):
    summary.csv        mediana, IQR, n por (carga, abordagem, trabalhadores)
    speedup.csv        aceleração = mediana(sequencial) / mediana(config), IC 95% bootstrap
    h1_9_vs_8.csv      H1: tempo com 9 vs 8 trabalhadores (grupos próprios, carga CPU)
    h2_coro_vs_exec.csv H2: corrotinas em grupo próprio (C) vs tarefas diretas (B)
    speedup_<carga>.png, box_<carga>.png

Notas de método:
  - A unidade experimental é UMA execução do lote (uma linha "measure" do CSV).
  - Linhas "warmup" e execuções inválidas são excluídas.
  - Testes: Mann-Whitney U (bilateral; não assume normalidade), tamanho de efeito
    Cliff's delta, IC 95% bootstrap para a razão das medianas; correção de Holm
    dentro de cada família de comparações (H1, H2).
  - Um p >= 0.05 NÃO demonstra equivalência; reportar o IC.
"""
import argparse
import os

import numpy as np
import pandas as pd

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt

try:
    from scipy.stats import mannwhitneyu, kruskal, shapiro, spearmanr
except ImportError:  # scipy opcional
    mannwhitneyu = kruskal = shapiro = spearmanr = None

RNG = np.random.default_rng(12345)
B = 5000  # reamostragens bootstrap
ORDER = ["sequential", "executor", "coroutines_pool", "coroutines_dispatchers"]


def load(paths):
    df = pd.concat([pd.read_csv(p) for p in paths], ignore_index=True)
    total = len(df)
    df = df[(df["phase"] == "measure")]
    bad = df[df["valid"].astype(str).str.lower() != "true"]
    if len(bad):
        print(f"AVISO: {len(bad)} execuções inválidas excluídas")
    df = df[df["valid"].astype(str).str.lower() == "true"].copy()
    df["elapsed_ms"] = df["elapsed_ns"] / 1e6
    print(f"{total} linhas lidas, {len(df)} execuções medidas válidas")
    return df


def boot_ratio_ci(a, b, n=B, alpha=0.05):
    """IC bootstrap (percentil) para mediana(a) / mediana(b), reamostrando a e b de forma independente."""
    a, b = np.asarray(a), np.asarray(b)
    ra = RNG.choice(a, (n, len(a))).astype(float)
    rb = RNG.choice(b, (n, len(b))).astype(float)
    ratios = np.median(ra, axis=1) / np.median(rb, axis=1)
    return np.quantile(ratios, alpha / 2), np.quantile(ratios, 1 - alpha / 2)


def cliffs_delta(a, b):
    """P(a > b) - P(a < b). |d|<0.147 desprezável, <0.33 pequeno, <0.474 médio, senão grande."""
    a, b = np.asarray(a)[:, None], np.asarray(b)[None, :]
    return float(((a > b).sum() - (a < b).sum()) / (a.size * b.size))


def mwu_p(a, b):
    if mannwhitneyu is None or len(a) < 2 or len(b) < 2:
        return float("nan")
    return float(mannwhitneyu(a, b, alternative="two-sided").pvalue)


def holm(pvals):
    p = np.asarray(pvals, dtype=float)
    out = np.full_like(p, np.nan)
    ok = ~np.isnan(p)
    idx = np.argsort(p[ok])
    m = ok.sum()
    adj = np.empty(m)
    running = 0.0
    for rank, i in enumerate(idx):
        running = max(running, (m - rank) * p[ok][i])
        adj[i] = min(1.0, running)
    out[ok] = adj
    return out


def summary(df):
    g = df.groupby(["workload", "approach", "workers"])["elapsed_ms"]
    s = g.agg(n="count", median="median",
              q1=lambda x: x.quantile(0.25), q3=lambda x: x.quantile(0.75),
              mean="mean", std="std").reset_index()
    s["iqr"] = s["q3"] - s["q1"]
    return s


def speedups(df):
    rows = []
    for wl, d in df.groupby("workload"):
        seq = d[d["approach"] == "sequential"]["elapsed_ms"].values
        if len(seq) == 0:
            continue
        for (ap, n), c in d.groupby(["approach", "workers"]):
            t = c["elapsed_ms"].values
            lo, hi = boot_ratio_ci(seq, t)
            rows.append(dict(workload=wl, approach=ap, workers=n, n=len(t),
                             speedup=np.median(seq) / np.median(t), ci_low=lo, ci_high=hi))
    return pd.DataFrame(rows)


def h1(df):
    rows = []
    for wl, d in df.groupby("workload"):
        if d["workload_kind"].iloc[0] != "CPU":
            continue
        for ap in ["executor", "coroutines_pool"]:
            t9 = d[(d.approach == ap) & (d.workers == 9)]["elapsed_ms"].values
            t8 = d[(d.approach == ap) & (d.workers == 8)]["elapsed_ms"].values
            if len(t9) and len(t8):
                lo, hi = boot_ratio_ci(t9, t8)
                rows.append(dict(workload=wl, approach=ap, n9=len(t9), n8=len(t8),
                                 median9=np.median(t9), median8=np.median(t8),
                                 ratio_9_over_8=np.median(t9) / np.median(t8), ci_low=lo, ci_high=hi,
                                 cliffs_delta=cliffs_delta(t9, t8), p=mwu_p(t9, t8)))
    out = pd.DataFrame(rows)
    if len(out):
        out["p_holm"] = holm(out["p"])
    return out


def h2(df):
    rows = []
    for wl, d in df.groupby("workload"):
        for n in sorted(d.workers.unique()):
            c = d[(d.approach == "coroutines_pool") & (d.workers == n)]["elapsed_ms"].values
            e = d[(d.approach == "executor") & (d.workers == n)]["elapsed_ms"].values
            if len(c) and len(e):
                lo, hi = boot_ratio_ci(c, e)
                rows.append(dict(workload=wl, workers=n, n_coro=len(c), n_exec=len(e),
                                 median_coro=np.median(c), median_exec=np.median(e),
                                 ratio_coro_over_exec=np.median(c) / np.median(e), ci_low=lo, ci_high=hi,
                                 cliffs_delta=cliffs_delta(c, e), p=mwu_p(c, e)))
    out = pd.DataFrame(rows)
    if len(out):
        out["p_holm"] = holm(out["p"])
    return out


def extras(df):
    """Verificações recomendadas na aula: normalidade, omnibus entre n, efeito da ordem."""
    out = {}
    if shapiro is None:
        return out
    # 1) Shapiro-Wilk por célula: quantas células rejeitam a normalidade (alfa 0.05)
    rows = []
    for (wl, ap, n), g in df.groupby(["workload", "approach", "workers"]):
        x = g["elapsed_ms"].values
        if len(x) >= 3:
            rows.append(dict(workload=wl, approach=ap, workers=n, shapiro_p=float(shapiro(x).pvalue)))
    sh = pd.DataFrame(rows)
    out["normality"] = sh
    # 2) Kruskal-Wallis entre níveis de n, por carga e abordagem concorrente
    rows = []
    for (wl, ap), g in df[df.approach != "sequential"].groupby(["workload", "approach"]):
        groups = [x["elapsed_ms"].values for _, x in g.groupby("workers")]
        h, pv = kruskal(*groups)
        N, k = len(g), len(groups)
        eps2 = (h - k + 1) / (N - k)  # epsilon-quadrado (tamanho do efeito)
        rows.append(dict(workload=wl, approach=ap, H=h, p=pv, epsilon_sq=eps2))
    out["kruskal"] = pd.DataFrame(rows)
    # 3) Efeito da posição na ronda: tempo normalizado pela mediana da célula vs. ordem
    rows = []
    d = df.copy()
    d["rel"] = d["elapsed_ms"] / d.groupby(["workload", "approach", "workers"])["elapsed_ms"].transform("median")
    for wl, g in d.groupby("workload"):
        r, pv = spearmanr(g["order_in_round"], g["rel"])
        rows.append(dict(workload=wl, spearman_rho=r, p=pv))
    out["order_effect"] = pd.DataFrame(rows)
    return out


def plots(df, sp, outdir):
    for wl, d in sp.groupby("workload"):
        fig, ax = plt.subplots(figsize=(5, 3.6))
        for ap in ORDER[1:]:
            c = d[d.approach == ap].sort_values("workers")
            if len(c):
                ax.errorbar(c.workers, c.speedup, yerr=[c.speedup - c.ci_low, c.ci_high - c.speedup],
                            marker="o", capsize=3, label=ap)
        ax.axhline(1.0, color="grey", lw=0.8, ls="--")
        ax.set_xlabel("workers / parallelism limit (n)")
        ax.set_ylabel("speedup vs sequential (median ratio)")
        ax.set_title(wl)
        ax.legend(fontsize=7)
        fig.tight_layout()
        fig.savefig(os.path.join(outdir, f"speedup_{wl}.png"), dpi=150)
        plt.close(fig)

    for wl, d in df.groupby("workload"):
        labels, data = [], []
        for ap in ORDER:
            for n in sorted(d[d.approach == ap].workers.unique()):
                labels.append("seq" if ap == "sequential" else f"{ap[:6]}\nn={n}")
                data.append(d[(d.approach == ap) & (d.workers == n)]["elapsed_ms"].values)
        fig, ax = plt.subplots(figsize=(max(6, 0.45 * len(labels)), 3.8))
        ax.boxplot(data)
        ax.set_xticks(range(1, len(labels) + 1))
        ax.set_xticklabels(labels, fontsize=6, rotation=90)
        ax.set_ylabel("batch time (ms)")
        ax.set_title(wl)
        fig.tight_layout()
        fig.savefig(os.path.join(outdir, f"box_{wl}.png"), dpi=150)
        plt.close(fig)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("csv", nargs="+")
    ap.add_argument("--out", default="analysis/out")
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    df = load(a.csv)
    s = summary(df); s.to_csv(os.path.join(a.out, "summary.csv"), index=False)
    sp = speedups(df); sp.to_csv(os.path.join(a.out, "speedup.csv"), index=False)
    t1 = h1(df); t1.to_csv(os.path.join(a.out, "h1_9_vs_8.csv"), index=False)
    t2 = h2(df); t2.to_csv(os.path.join(a.out, "h2_coro_vs_exec.csv"), index=False)
    ex = extras(df)
    for name, t in ex.items():
        t.to_csv(os.path.join(a.out, f"{name}.csv"), index=False)
    plots(df, sp, a.out)
    pd.set_option("display.width", 160)
    print("\n== Resumo (ms) ==\n", s.round(2).to_string(index=False))
    print("\n== Aceleração ==\n", sp.round(3).to_string(index=False))
    if len(t1):
        print("\n== H1 (9 vs 8, CPU) ==\n", t1.round(4).to_string(index=False))
    if len(t2):
        print("\n== H2 (C vs B) ==\n", t2.round(4).to_string(index=False))
    if ex:
        sh = ex["normality"]
        print(f"\n== Normalidade (Shapiro-Wilk) == {int((sh.shapiro_p < 0.05).sum())}/{len(sh)} células rejeitam a normalidade (p<0.05)")
        print("\n== Kruskal-Wallis entre n ==\n", ex["kruskal"].round(4).to_string(index=False))
        print("\n== Efeito da ordem ==\n", ex["order_effect"].round(4).to_string(index=False))
    print(f"\nFicheiros em {a.out}")


if __name__ == "__main__":
    main()
