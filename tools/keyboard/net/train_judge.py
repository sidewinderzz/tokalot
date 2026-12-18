#!/usr/bin/env python3
"""Trains the keyboard's neural judge (app/src/main/java/com/tokalot/app/Judge.kt).

Input: CSV files the bench writes with -Dharvest=<csv> (one proposal per row: Judge.IN features, then the label
1 = the change was what was meant, 0 = the typed word was meant, 2 = neither (a slip changed into the wrong word),
then the source: 0 space, 1 check, 2 decoder). "Neither" counts as a change to stop (a typo shows; a wrong word
slips by unseen), at --neither-weight.
Output: the weights file Judge.Weights.parse reads (assets/keyboard/judge.txt).

A small network (one tanh layer) trained with Adam in plain numpy; no GPU needed at this size. The last 15 % of
rows (by file order, so whole sentences stay together) are held out to choose the epoch and report how many right
changes the judge keeps and how many wrong ones it stops.

  python3 train_judge.py --out judge.txt --hidden 16 h1.csv h2.csv
"""
import argparse
import numpy as np


def load(paths):
    rows = []
    for p in paths:
        with open(p) as f:
            for line in f:
                line = line.strip()
                if line:
                    rows.append([float(v) for v in line.split(",")])
    a = np.array(rows, dtype=np.float64)
    return a[:, :-2], a[:, -2].astype(int), a[:, -1].astype(int)


def report(name, p, lab, src, thr=0.5):
    keep = p >= thr
    y = lab
    out = [f"{name}: n={len(y)}"]
    for s, label in ((None, "all"), (0, "space"), (1, "check"), (2, "decoder")):
        m = np.ones_like(y, bool) if s is None else src == s
        r, w, nb = m & (y == 1), m & (y == 0), m & (y == 2)
        if m.sum() == 0:
            continue
        def pc(mask, kept):
            return f"{(keep[mask] if kept else ~keep[mask]).mean() * 100:.1f}% of {mask.sum()}" if mask.sum() else "-"
        out.append(f"{label}: right kept {pc(r, True)}, typed-was-meant stopped {pc(w, False)}, neither stopped {pc(nb, False)}")
    print("  " + "\n  ".join(out))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("csv", nargs="+")
    ap.add_argument("--out", required=True)
    ap.add_argument("--hidden", type=int, default=16)
    ap.add_argument("--epochs", type=int, default=400)
    ap.add_argument("--lr", type=float, default=0.01)
    ap.add_argument("--l2", type=float, default=1e-4)
    ap.add_argument("--wrong-weight", type=float, default=2.0, help="cost of letting a wrong change through vs stopping a right one")
    ap.add_argument("--neither-weight", type=float, default=0.5)
    ap.add_argument("--seed", type=int, default=1)
    a = ap.parse_args()

    x, lab, src = load(a.csv)
    y = (lab == 1).astype(np.float64)
    n, d = x.shape
    print("labels: right", (lab == 1).sum(), "typed was meant", (lab == 0).sum(), "neither", (lab == 2).sum())
    cut = int(n * 0.85)
    mean = x[:cut].mean(0)
    sd = x[:cut].std(0)
    sd[sd < 1e-6] = 1.0
    xs = (x - mean) / sd
    xt, yt, xv, yv = xs[:cut], y[:cut], xs[cut:], y[cut:]
    def weights(lb):
        return np.where(lb == 0, a.wrong_weight, np.where(lb == 2, a.neither_weight, 1.0))
    cw = weights(lab[:cut])
    cw /= cw.mean()

    rng = np.random.default_rng(a.seed)
    h = a.hidden
    params = {
        "w1": rng.normal(0, 1 / np.sqrt(d), (h, d)), "b1": np.zeros(h),
        "w2": rng.normal(0, 1 / np.sqrt(h), h), "b2": np.array(0.0),
    }
    m = {k: np.zeros_like(v) for k, v in params.items()}
    v2 = {k: np.zeros_like(v) for k, v in params.items()}

    def forward(P, X):
        hid = np.tanh(X @ P["w1"].T + P["b1"])
        return hid, hid @ P["w2"] + P["b2"]

    def loss(P, X, Y, W=None):
        _, z = forward(P, X)
        l = np.logaddexp(0, z) - Y * z
        return float((l * (W if W is not None else 1)).mean())

    best, best_p, t = 1e9, None, 0
    batch = 256
    for ep in range(a.epochs):
        order = rng.permutation(cut)
        for i in range(0, cut, batch):
            idx = order[i:i + batch]
            X, Y, W = xt[idx], yt[idx], cw[idx]
            hid, z = forward(params, X)
            g = (1 / (1 + np.exp(-z)) - Y) * W / len(idx)
            grads = {
                "w2": hid.T @ g + a.l2 * params["w2"], "b2": np.array(g.sum()),
            }
            gh = np.outer(g, params["w2"]) * (1 - hid ** 2)
            grads["w1"] = gh.T @ X + a.l2 * params["w1"]
            grads["b1"] = gh.sum(0)
            t += 1
            for k in params:
                m[k] = 0.9 * m[k] + 0.1 * grads[k]
                v2[k] = 0.999 * v2[k] + 0.001 * grads[k] ** 2
                params[k] = params[k] - a.lr * (m[k] / (1 - 0.9 ** t)) / (np.sqrt(v2[k] / (1 - 0.999 ** t)) + 1e-8)
        vw = weights(lab[cut:])
        vl = loss(params, xv, yv, vw / vw.mean())
        if vl < best:
            best, best_p, best_ep = vl, {k: v.copy() for k, v in params.items()}, ep
        elif ep - best_ep > 40:
            break
    print(f"rows {n} (train {cut}, held out {n - cut}), features {d}, hidden {h}; best epoch {best_ep}, held-out loss {best:.4f}")
    P = best_p
    pt = 1 / (1 + np.exp(-forward(P, xt)[1]))
    pv = 1 / (1 + np.exp(-forward(P, xv)[1]))
    report("train", pt, lab[:cut], src[:cut])
    report("held out", pv, lab[cut:], src[cut:])

    def line(v):
        return " ".join(f"{float(e):.6g}" for e in np.atleast_1d(v))
    with open(a.out, "w") as f:
        f.write(f"# Tokalot keyboard judge: {d} inputs, {h} tanh, 1 output. Trained by tools/keyboard/net/train_judge.py on {n} bench proposals.\n")
        f.write(f"{d} {h}\n{line(mean)}\n{line(sd)}\n")
        for r in P["w1"]:
            f.write(line(r) + "\n")
        f.write(f"{line(P['b1'])}\n{line(P['w2'])}\n{float(P['b2']):.6g}\n")
    print("wrote", a.out)


if __name__ == "__main__":
    main()
