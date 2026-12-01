#!/usr/bin/env python3
"""
Compara duas corridas completas (ex.: corrida principal vs. réplica).

Uso:
    python analysis/compare_runs.py principal.csv replica.csv --out analysis/out_replica

Para cada carga x abordagem x n: mediana de cada corrida, razão réplica/principal
com IC 95% por bootstrap, e se a aceleração muda. Só usa execuções "measure" válidas.
"""
import argparse
import os

import numpy as np
import pandas as pd

RNG = np.random.default_rng(2026)


def load(path):
    d = pd.read_csv(path)
    d = d[(d["phase"] == "measure") & (d["valid"].astype(str).str.lower() == "true")].copy()
    d["elapsed_ms"] = d["elapsed_ns"] / 1e6
    return d


def ratio_ci(a, b, n=5000):
    a, b = np.asarray(a), np.asarray(b)
    r = np.median(RNG.choice(a, (n, len(a))), 1) / np.median(RNG.choice(b, (n, len(b))), 1)
    return np.quantile(r, [0.025, 0.975])


def speedups(d):
    out = {}
    for wl, g in d.groupby("workload"):
        seq = g[g.approach == "sequential"]["elapsed_ms"].median()
        for (ap, n), c in g.groupby(["approach", "workers"]):
            out[(wl, ap, n)] = seq / c["elapsed_ms"].median()
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("principal")
    ap.add_argument("replica")
    ap.add_argument("--out", default="analysis/out_replica")
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    p, r = load(a.principal), load(a.replica)
    sp_p, sp_r = speedups(p), speedups(r)
    rows = []
    for (wl, apr, n), g in p.groupby(["workload", "approach", "workers"]):
        h = r[(r.workload == wl) & (r.approach == apr) & (r.workers == n)]["elapsed_ms"].values
        if len(h) == 0:
            continue
        lo, hi = ratio_ci(h, g["elapsed_ms"].values)
        rows.append(dict(
            workload=wl, approach=apr, workers=n,
            median_principal=g["elapsed_ms"].median(), median_replica=np.median(h),
            ratio_replica_over_principal=np.median(h) / g["elapsed_ms"].median(), ci_low=lo, ci_high=hi,
            speedup_principal=sp_p[(wl, apr, n)], speedup_replica=sp_r[(wl, apr, n)],
            cv_principal=g["elapsed_ms"].std() / g["elapsed_ms"].mean(), cv_replica=np.std(h, ddof=1) / np.mean(h),
        ))
    t = pd.DataFrame(rows)
    t.to_csv(os.path.join(a.out, "replica_vs_principal.csv"), index=False)
    pd.set_option("display.width", 200)
    print(t.round(3).to_string(index=False))
    print("\n== Resumo por carga ==")
    s = t.groupby("workload").agg(
        ratio_median=("ratio_replica_over_principal", "median"),
        ratio_min=("ratio_replica_over_principal", "min"),
        ratio_max=("ratio_replica_over_principal", "max"),
        cv_principal=("cv_principal", "median"),
        cv_replica=("cv_replica", "median"),
    )
    print(s.round(3).to_string())
    s.to_csv(os.path.join(a.out, "summary_by_workload.csv"))


if __name__ == "__main__":
    main()
