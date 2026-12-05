#!/usr/bin/env python3
"""Slices every test model with several printers' stock profiles using the OrcaSlicer command line,
then reports print time, filament weight and layer count for each.

Usage: python3 run.py <extracted AppImage dir> <models dir> <out dir> [<profiles dir>]
"""
import csv
import glob
import json
import os
import re
import subprocess
import sys
import time

PRINTERS = [
    "Geeetech M1 0.4 nozzle",
    "Bambu Lab A1 mini 0.4 nozzle",
    "Bambu Lab P1S 0.4 nozzle",
    "Prusa MK4 0.4 nozzle",
    "Prusa MINI 0.4 nozzle",
]

app, models_dir, out = sys.argv[1], sys.argv[2], sys.argv[3]
os.makedirs(out, exist_ok=True)
log = open(os.path.join(out, "log.txt"), "w")


def say(*a):
    s = " ".join(str(x) for x in a)
    print(s, flush=True)
    log.write(s + "\n")
    log.flush()


# ------------------------------------------------------------------ profiles

# Profiles come from the OrcaSlicer source tree (4th argument); the AppImage packs its own copy.
res = sys.argv[4] if len(sys.argv) > 4 else None
if not res:
    for cand in glob.glob(os.path.join(app, "**", "profiles"), recursive=True):
        if os.path.isdir(os.path.join(cand, "BBL")):
            res = cand
            break
if not res:
    sys.exit("no resources/profiles found in " + app)
say("profiles:", res)

index = {}      # vendor -> name -> json
by_name = {}    # name -> [(vendor, json)]
all_json = glob.glob(os.path.join(res, "**", "*.json"), recursive=True)
say("json files:", len(all_json), all_json[:5])
bad = 0
for path in all_json:
    rel = os.path.relpath(path, res)
    vendor = rel.split(os.sep)[0]
    if rel.count(os.sep) == 0:
        vendor = os.path.splitext(rel)[0]
    try:
        j = json.load(open(path, encoding="utf-8-sig"))
    except Exception as e:
        bad += 1
        if bad <= 3:
            say("bad json", path, e)
        continue
    if not isinstance(j, dict) or "name" not in j:
        continue
    index.setdefault(vendor, {})[j["name"]] = j
    by_name.setdefault(j["name"], []).append((vendor, j))
say("indexed", len(by_name), "names,", bad, "unreadable; vendors:", sorted(index)[:80])
for key in ("Geeetech", "A1 mini", "P1S", "MK4", "MINI"):
    say(key, "machines:", sorted(n for n in by_name if key in n and "nozzle" in n)[:12])


def find(name, vendor=None):
    if vendor and name in index.get(vendor, {}):
        return vendor, index[vendor][name]
    hits = by_name.get(name)
    if hits:
        return hits[0]
    return None, None


def flatten(name, vendor=None, depth=0):
    v, j = find(name, vendor)
    if j is None:
        raise KeyError(name)
    merged = {}
    parent = j.get("inherits")
    if parent and depth < 20:
        merged.update(flatten(parent, v, depth + 1))
    merged.update(j)
    return merged


def user_preset(merged, kind, label):
    p = dict(merged)
    p["name"] = label
    p["inherits"] = ""
    p["from"] = "User"
    p["type"] = kind
    p.pop("instantiation", None)
    if kind in ("process", "filament"):
        p["compatible_printers"] = []
        p["compatible_printers_condition"] = ""
    return p


def first(v):
    return v[0] if isinstance(v, list) and v else v


presets = {}
for printer in PRINTERS:
    v, mj = find(printer)
    if mj is None:
        near = [n for n in by_name if printer.split(" 0.4")[0].lower() in n.lower() and "nozzle" in n.lower()][:8]
        say("MISSING printer", printer, "near:", near)
        continue
    machine = flatten(printer, v)
    proc_name = first(machine.get("default_print_profile"))
    fil_name = first(machine.get("default_filament_profile"))
    try:
        process = flatten(proc_name, v)
        filament = flatten(fil_name, v)
    except KeyError as e:
        say("MISSING preset for", printer, e)
        continue
    d = os.path.join(out, "presets", re.sub(r"[^A-Za-z0-9]+", "_", printer))
    os.makedirs(d, exist_ok=True)
    files = []
    for kind, data, label in (("machine", machine, "bench " + printer), ("process", process, "bench " + proc_name),
                              ("filament", filament, "bench " + fil_name)):
        f = os.path.join(d, kind + ".json")
        json.dump(user_preset(data, kind, label), open(f, "w"), indent=1)
        files.append(f)
    presets[printer] = (files, proc_name, fil_name)
    say("preset", printer, "|", proc_name, "|", fil_name)

# ------------------------------------------------------------------ slicing

apprun = os.path.join(app, "AppRun")
if not os.path.exists(apprun):
    apprun = glob.glob(os.path.join(app, "**", "orca-slicer"), recursive=True)[0]


def duration(s):
    total, num, unit_seen = 0.0, "", False
    for tok in re.findall(r"(\d+(?:\.\d+)?)\s*([dhms])", s):
        total += float(tok[0]) * {"d": 86400, "h": 3600, "m": 60, "s": 1}[tok[1]]
        unit_seen = True
    return total if unit_seen else None


def parse_gcode(path):
    data = open(path, "rb").read()
    text = (data[:200000] + b"\n" + data[-400000:]).decode("utf-8", "ignore")
    info = {}
    m = re.search(r"total estimated time:\s*([^;\n]+)", text)
    if m:
        info["time_s"] = duration(m.group(1))
    m = re.search(r"estimated printing time \(normal mode\)\s*=\s*([^\n]+)", text)
    if m and "time_s" not in info:
        info["time_s"] = duration(m.group(1))
    m = re.search(r"model printing time:\s*([^;\n]+)", text)
    if m:
        info["model_time_s"] = duration(m.group(1))
    m = re.search(r"total filament weight \[g\]\s*[:=]\s*([\d.]+)", text) or re.search(r"filament used \[g\]\s*=\s*([\d.,\s]+)", text)
    if m:
        info["grams"] = sum(float(x) for x in re.findall(r"[\d.]+", m.group(1)))
    m = re.search(r"total filament length \[mm\]\s*[:=]\s*([\d.]+)", text) or re.search(r"filament used \[mm\]\s*=\s*([\d.]+)", text)
    if m:
        info["mm"] = float(m.group(1))
    m = re.search(r"total layer number:\s*(\d+)", text) or re.search(r"total layers count\s*=\s*(\d+)", text)
    if m:
        info["layers"] = int(m.group(1))
    else:
        info["layers"] = len(re.findall(r"^;LAYER_CHANGE", data.decode("utf-8", "ignore"), re.M))
    return info


rows = []
stls = sorted(glob.glob(os.path.join(models_dir, "*.stl")))
for printer, (files, proc_name, fil_name) in presets.items():
    for stl in stls:
        model = os.path.splitext(os.path.basename(stl))[0]
        od = os.path.join(out, "slices", re.sub(r"[^A-Za-z0-9]+", "_", printer), model)
        os.makedirs(od, exist_ok=True)
        cmd = ["xvfb-run", "-a", apprun, "--slice", "0", "--arrange", "1",
               "--load-settings", files[0] + ";" + files[1], "--load-filaments", files[2],
               "--outputdir", od, stl]
        t0 = time.time()
        try:
            p = subprocess.run(cmd, capture_output=True, text=True, timeout=600)
            rc, err = p.returncode, (p.stdout + p.stderr)[-1500:]
        except subprocess.TimeoutExpired:
            rc, err = -9, "timeout"
        gcodes = glob.glob(os.path.join(od, "**", "*.gcode"), recursive=True)
        row = {"printer": printer, "model": model, "rc": rc, "secs": round(time.time() - t0, 1)}
        if gcodes:
            row.update(parse_gcode(gcodes[0]))
        else:
            say("NO GCODE", printer, model, "rc", rc, "\n", err)
        rows.append(row)
        say(printer, model, row)

keys = ["printer", "model", "time_s", "model_time_s", "grams", "mm", "layers", "rc", "secs"]
with open(os.path.join(out, "results.csv"), "w", newline="") as f:
    w = csv.DictWriter(f, fieldnames=keys, extrasaction="ignore")
    w.writeheader()
    for r in rows:
        w.writerow(r)

# ------------------------------------------------------------------ summary


def mins(s):
    return None if s is None else s / 60.0


table = {}
for r in rows:
    table.setdefault(r["model"], {})[r["printer"]] = r

lines = ["# Slice benchmark", "", "Profiles: " + "; ".join(f"{p}: {v[1]} + {v[2]}" for p, v in presets.items()), "",
         "| Model | " + " | ".join(presets) + " |", "|---|" + "---|" * len(presets)]
for model in sorted(table):
    cells = []
    for printer in presets:
        r = table[model].get(printer, {})
        t, g, l = mins(r.get("time_s")), r.get("grams"), r.get("layers")
        cells.append("–" if t is None else f"{t:.1f} min · {g or 0:.1f} g · {l or 0} L")
    lines.append(f"| {model} | " + " | ".join(cells) + " |")

ref = PRINTERS[0]
if ref in presets:
    lines += ["", f"## {ref} vs others (time ratio, {ref} ÷ other)", ""]
    for other in presets:
        if other == ref:
            continue
        ratios = []
        for model in table:
            a, b = table[model].get(ref, {}).get("time_s"), table[model].get(other, {}).get("time_s")
            if a and b:
                ratios.append(a / b)
        if ratios:
            ratios.sort()
            lines.append(f"- {other}: median {ratios[len(ratios)//2]:.2f}x, range {ratios[0]:.2f}–{ratios[-1]:.2f}x ({len(ratios)} models)")

    # least squares: minutes = a + b*grams + c*layers
    pts = [(table[m][ref]["grams"], table[m][ref]["layers"], mins(table[m][ref]["time_s"]))
           for m in table if table[m].get(ref, {}).get("time_s") and table[m][ref].get("grams")]
    if len(pts) >= 4:
        import itertools
        X = [[1.0, g, l] for g, l, _ in pts]
        y = [t for _, _, t in pts]
        A = [[sum(X[k][i] * X[k][j] for k in range(len(X))) for j in range(3)] for i in range(3)]
        bvec = [sum(X[k][i] * y[k] for k in range(len(X))) for i in range(3)]
        # solve 3x3
        M = [A[i] + [bvec[i]] for i in range(3)]
        for c in range(3):
            piv = max(range(c, 3), key=lambda r: abs(M[r][c]))
            M[c], M[piv] = M[piv], M[c]
            for r in range(3):
                if r != c and M[c][c]:
                    f = M[r][c] / M[c][c]
                    M[r] = [M[r][k] - f * M[c][k] for k in range(4)]
        coef = [M[i][3] / M[i][i] for i in range(3)]
        errs = [abs((coef[0] + coef[1] * g + coef[2] * l) - t) / t for g, l, t in pts]
        lines += ["", f"## {ref} estimate from weight and layers", "",
                  f"minutes ≈ {coef[0]:.2f} + {coef[1]:.3f} × grams + {coef[2]:.4f} × layers",
                  f"mean error {100*sum(errs)/len(errs):.0f}%, worst {100*max(errs):.0f}% over {len(pts)} models"]

summary = "\n".join(lines) + "\n"
open(os.path.join(out, "summary.md"), "w").write(summary)
say(summary)
if os.environ.get("GITHUB_STEP_SUMMARY"):
    open(os.environ["GITHUB_STEP_SUMMARY"], "a").write(summary)
