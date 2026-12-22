#!/usr/bin/env python3
"""Trains the keyboard's learned word picker (app/src/main/java/com/tokalot/app/Picker.kt).

Input: CSV files the bench writes with -Dpharvest=<csv>: one row per word on a shortlist (Picker.F numbers, then
1 if it was the word meant, then the shortlist's number). Item 0 of each shortlist is the word as typed. Only
shortlists that hold the meant word are written. Output: assets/keyboard/picker.txt.

Each word is scored by the same small network (one tanh layer, no output bias: only differences matter) and the
shortlist is a softmax over those scores, trained to put the meant word on top (cross-entropy), plain numpy.
Changing a word that was typed right costs --wrong-weight times more than missing a fix. The last 15 % of
shortlists are held out to pick the epoch and to report.

  python3 train_picker.py --out picker.txt a.csv b.csv
"""
import argparse
import numpy as np


def load(paths):
    feats, lab, grp = [], [], []
    base = 0
    for p in paths:
        top = 0
        with open(p) as f:
            for line in f:
                v = line.strip().split(",")
                if len(v) < 3:
                    continue
                feats.append([float(t) for t in v[:-2]])
                lab.append(int(v[-2]))
                g = int(v[-1])
                grp.append(base + g)
                top = max(top, g)
        base += top + 1
    x = np.array(feats)
    lab = np.array(lab)
    grp = np.array(grp)
    # Shortlists as index ranges (rows of one shortlist are consecutive).
    starts = np.flatnonzero(np.r_[True, grp[1:] != grp[:-1]])
    ends = np.r_[starts[1:], len(grp)]
    return x, lab, list(zip(starts, ends))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("csv", nargs="+")
    ap.add_argument("--out", required=True)
    ap.add_argument("--hidden", type=int, default=16)
    ap.add_argument("--epochs", type=int, default=60)
    ap.add_argument("--lr", type=float, default=0.005)
    ap.add_argument("--l2", type=float, default=1e-4)
    ap.add_argument("--wrong-weight", type=float, default=3.0)
    ap.add_argument("--seed", type=int, default=1)
    a = ap.parse_args()

    x, lab, groups = load(a.csv)
    rng = np.random.default_rng(a.seed)
    rng.shuffle(groups)
    cut = int(len(groups) * 0.85)
    tr, va = groups[:cut], groups[cut:]
    tr_rows = np.concatenate([np.arange(s, e) for s, e in tr])
    mean = x[tr_rows].mean(0)
    sd = x[tr_rows].std(0)
    sd[sd < 1e-6] = 1.0
    xs = (x - mean) / sd
    d = x.shape[1]
    h = a.hidden

    # Group arrays padded to the longest shortlist.
    L = max(e - s for s, e in groups)

    def pack(gs):
        X = np.zeros((len(gs), L, d)); M = np.zeros((len(gs), L), bool); Y = np.zeros(len(gs), int); W = np.ones(len(gs))
        typed_right = np.zeros(len(gs), bool)
        for k, (s, e) in enumerate(gs):
            n = e - s
            X[k, :n] = xs[s:e]; M[k, :n] = True
            Y[k] = int(np.argmax(lab[s:e]))
            typed_right[k] = Y[k] == 0
        W[typed_right] = a.wrong_weight
        return X, M, Y, W, typed_right

    Xt, Mt, Yt, Wt, Tt = pack(tr)
    Xv, Mv, Yv, Wv, Tv = pack(va)
    P = {"w1": rng.normal(0, 1 / np.sqrt(d), (h, d)), "b1": np.zeros(h), "w2": rng.normal(0, 1 / np.sqrt(h), h)}
    m = {k: np.zeros_like(v) for k, v in P.items()}
    v2 = {k: np.zeros_like(v) for k, v in P.items()}

    def fwd(P, X, M):
        hid = np.tanh(X @ P["w1"].T + P["b1"])
        s = hid @ P["w2"]
        s = np.where(M, s, -1e9)
        return hid, s

    def loss(P, X, M, Y, W):
        _, s = fwd(P, X, M)
        s = s - s.max(1, keepdims=True)
        lse = np.log(np.exp(s).sum(1))
        return float(((lse - s[np.arange(len(Y)), Y]) * W).sum() / W.sum())

    def report(name, X, M, Y, T):
        _, s = fwd(P, X, M)
        pick = s.argmax(1)
        right = pick == Y
        print(f"  {name}: {len(Y)} shortlists, right {right.mean() * 100:.2f}%; typed right {T.sum()}: changed {(pick[T] != 0).mean() * 100:.2f}%; "
              f"typo {(~T).sum()}: fixed {right[~T].mean() * 100:.2f}%")

    def engine(X, M, Y, T, name):
        # The hand-tuned engine's pick: the item flagged x[1] (raw value 1), else the word as typed.
        raw = X * sd + mean
        flag = (raw[:, :, 1] > 0.5) & M
        pick = np.where(flag.any(1), flag.argmax(1), 0)
        right = pick == Y
        print(f"  {name} (engine): right {right.mean() * 100:.2f}%; typed right changed {(pick[T] != 0).mean() * 100:.2f}%; typo fixed {right[~T].mean() * 100:.2f}%")

    best, best_p, best_ep, t = 1e9, None, 0, 0
    bs = 512
    for ep in range(a.epochs):
        order = rng.permutation(len(Yt))
        for i in range(0, len(order), bs):
            idx = order[i:i + bs]
            X, M, Y, W = Xt[idx], Mt[idx], Yt[idx], Wt[idx]
            hid, s = fwd(P, X, M)
            s = s - s.max(1, keepdims=True)
            p = np.exp(s); p /= p.sum(1, keepdims=True)
            g = p.copy(); g[np.arange(len(Y)), Y] -= 1
            g *= (W / W.sum())[:, None]
            g = np.where(M, g, 0)
            gw2 = np.einsum("bl,blh->h", g, hid) + a.l2 * P["w2"]
            gh = g[:, :, None] * P["w2"][None, None, :] * (1 - hid ** 2)
            gw1 = np.einsum("blh,bld->hd", gh, X) + a.l2 * P["w1"]
            gb1 = gh.sum((0, 1))
            grads = {"w1": gw1, "b1": gb1, "w2": gw2}
            t += 1
            for k in P:
                m[k] = 0.9 * m[k] + 0.1 * grads[k]
                v2[k] = 0.999 * v2[k] + 0.001 * grads[k] ** 2
                P[k] = P[k] - a.lr * (m[k] / (1 - 0.9 ** t)) / (np.sqrt(v2[k] / (1 - 0.999 ** t)) + 1e-8)
        vl = loss(P, Xv, Mv, Yv, Wv)
        if vl < best:
            best, best_p, best_ep = vl, {k: v.copy() for k, v in P.items()}, ep
        elif ep - best_ep > 10:
            break
    P = best_p
    print(f"shortlists {len(groups)} (train {len(tr)}, held out {len(va)}), F {d}, hidden {h}; best epoch {best_ep}, held-out loss {best:.4f}")
    report("train", Xt, Mt, Yt, Tt)
    report("held out", Xv, Mv, Yv, Tv)
    engine(Xv, Mv, Yv, Tv, "held out")

    def line(v):
        return " ".join(f"{float(e):.6g}" for e in np.atleast_1d(v))
    with open(a.out, "w") as f:
        f.write(f"# Tokalot keyboard picker: {d} numbers a word, {h} tanh, 1 score. Trained by tools/keyboard/net/train_picker.py on {len(groups)} shortlists.\n")
        f.write(f"{d} {h}\n{line(mean)}\n{line(sd)}\n")
        for r in P["w1"]:
            f.write(line(r) + "\n")
        f.write(f"{line(P['b1'])}\n{line(P['w2'])}\n")
    print("wrote", a.out)


if __name__ == "__main__":
    main()
