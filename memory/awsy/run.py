#!/usr/bin/env python3
# This Source Code Form is subject to the terms of the Mozilla Public
# License, v. 2.0. If a copy of the MPL was not distributed with this
# file, You can obtain one at https://mozilla.org/MPL/2.0/.

"""Run AWSY (./mach awsy-test, tp6) on every allocator build and summarize it.

usage: run.py [--rounds N] [--builds a,b] [--out DIR] [--quick]
              [--checkpoint NAME] [--rescore] ...

Each round runs every build once, with the build order rotated from round to
round. Each run keeps its memory reports in <out>/reports/<tag>/ and appends
one JSON line to <out>/raw.jsonl; re-running with the same --out skips the
runs already recorded. --rescore rereads the reports for --checkpoint and
rewrites raw.jsonl and awsy.csv without running anything. <out>/awsy.csv has one row per build and one column per
metric, each the median over the runs, read from the checkpoint's report.

While each run is going, the summed phys_footprint of the build's Firefox
processes is sampled every --sample-interval seconds into
<out>/samples/<tag>.csv. <out>/footprint-timeline.csv has one row per sample
time, counted from when the first Firefox process appeared, and one column per
build, each the median over the runs still going at that time.

A run counts as good when the checkpoint's report was written and no process
crashed.
"""

import argparse
import collections
import csv
import ctypes
import datetime
import gzip
import json
import os
import re
import statistics
import subprocess
import sys
import threading
import time

HERE = os.path.dirname(os.path.abspath(__file__))
FIREFOX = os.path.normpath(os.path.join(HERE, "..", ".."))

# name -> (objdir, mozconfig)
BUILDS = {
    "baseline": ("obj-host-opt", "mozconfig-baseline"),
    "jemalloc5": ("obj-jemalloc5", "mozconfig-jemalloc5"),
    "aimalloc": ("obj-aimalloc", "mozconfig-aimalloc"),
    "aimalloc-secure": ("obj-aimalloc-secure", "mozconfig-aimalloc-secure"),
}

METRICS = ["resident_mb", "rss_mb", "uss_mb", "footprint_mb", "processes"]


def log(msg):
    print(f"[{datetime.datetime.now():%H:%M:%S}] {msg}", flush=True)


def exe_path(a, build):
    return os.path.join(
        a.firefox,
        BUILDS[build][0],
        "dist",
        "Nightly.app",
        "Contents",
        "MacOS",
        "firefox",
    )


def checkpoint_report(dirpath, checkpoint):
    """The checkpoint's report from the last AWSY iteration, or None."""
    pat = re.compile(rf"memory-report-{checkpoint}-(\d+)\.json\.gz$")
    found = (
        [(int(m.group(1)), f) for f in os.listdir(dirpath) if (m := pat.match(f))]
        if os.path.isdir(dirpath)
        else []
    )
    return os.path.join(dirpath, max(found)[1]) if found else None


def report_metrics(path):
    """Per-checkpoint memory totals in MiB, from the top-level reporters.

    resident_mb is AWSY's "Resident Memory": the main process's RSS plus the
    USS of every child process. rss_mb, uss_mb and footprint_mb sum resident,
    resident-unique and resident-phys-footprint over all processes."""
    with gzip.open(path, "rt") as f:
        reports = json.load(f)["reports"]
    procs = collections.defaultdict(dict)
    for r in reports:
        if r["path"] in ("resident", "resident-unique", "resident-phys-footprint"):
            procs[r["process"]][r["path"]] = r["amount"]
    mib = 2**20
    main = [v for p, v in procs.items() if p.startswith("Main")]
    children = [v for p, v in procs.items() if not p.startswith("Main")]
    if len(main) != 1:
        raise ValueError(f"{path}: expected one main process, found {len(main)}")
    return {
        "resident_mb": (
            main[0]["resident"] + sum(v.get("resident-unique", 0) for v in children)
        )
        / mib,
        "rss_mb": sum(v.get("resident", 0) for v in procs.values()) / mib,
        "uss_mb": sum(v.get("resident-unique", 0) for v in procs.values()) / mib,
        "footprint_mb": sum(v.get("resident-phys-footprint", 0) for v in procs.values())
        / mib,
        "processes": len(procs),
    }


class FootprintSampler(threading.Thread):
    """Samples the summed phys_footprint of every process running an executable
    under app_dir, every interval seconds, until stop() is called.

    Uses libproc's proc_pid_rusage, which reads the same phys_footprint that
    footprint(1), top(1)'s MEM column and the resident-phys-footprint reporter
    show. rows gets (t_s, footprint_mb, processes), with t_s counted from the
    first sample that found a process."""

    RUSAGE_INFO_V2 = 2
    PHYS_FOOTPRINT_OFFSET = 16 + 7 * 8

    def __init__(self, app_dir, interval):
        super().__init__(daemon=True)
        self.app_dir = app_dir.rstrip("/") + "/"
        self.interval = interval
        self.rows = []
        self._done = threading.Event()
        self._libproc = ctypes.CDLL("/usr/lib/libproc.dylib")
        self._ours = {}

    def stop(self):
        self._done.set()
        self.join()

    def _sample(self):
        lp = self._libproc
        n = lp.proc_listallpids(None, 0)
        pids = (ctypes.c_int * (n + 64))()
        n = lp.proc_listallpids(pids, ctypes.sizeof(pids))
        path = ctypes.create_string_buffer(4096)
        info = ctypes.create_string_buffer(512)
        total = count = 0
        live = set(pids[:n])
        self._ours = {p: v for p, v in self._ours.items() if p in live}
        for pid in live:
            if pid not in self._ours:
                k = lp.proc_pidpath(pid, path, ctypes.sizeof(path))
                self._ours[pid] = k > 0 and path.value.decode(
                    errors="replace"
                ).startswith(self.app_dir)
            if (
                self._ours[pid]
                and lp.proc_pid_rusage(pid, self.RUSAGE_INFO_V2, info) == 0
            ):
                total += ctypes.c_uint64.from_buffer(
                    info, self.PHYS_FOOTPRINT_OFFSET
                ).value
                count += 1
        return total, count

    def run(self):
        start = time.monotonic()
        first = None
        k = 0
        while not self._done.is_set():
            total, count = self._sample()
            if count and first is None:
                first = k
            if first is not None:
                self.rows.append((
                    round((k - first) * self.interval, 3),
                    total / 2**20,
                    count,
                ))
            k = max(k + 1, int((time.monotonic() - start) / self.interval) + 1)
            self._done.wait(max(0, start + k * self.interval - time.monotonic()))


def samples_path(out, tag):
    return os.path.join(out, "samples", f"{tag}.csv")


def run_awsy(a, build, tag):
    results = os.path.join(a.out, "reports", tag)
    os.makedirs(results, exist_ok=True)
    os.makedirs(os.path.dirname(a.web_root), exist_ok=True)
    cmd = [
        "./mach",
        "awsy-test",
        "--binary",
        exe_path(a, build),
        "--results",
        results,
        "--web-root",
        a.web_root,
    ] + a.awsy_arg
    if a.quick:
        cmd.append("--quick")
    env = dict(os.environ, MOZCONFIG=os.path.join(a.firefox, BUILDS[build][1]))
    logpath = os.path.join(a.out, "logs", f"{tag}.log")
    sampler = None
    if a.sample_interval > 0:
        app = os.path.join(a.firefox, BUILDS[build][0], "dist", "Nightly.app")
        sampler = FootprintSampler(app, a.sample_interval)
        sampler.start()
    t0 = time.time()
    try:
        with open(logpath, "w") as logf:
            p = subprocess.run(
                cmd,
                cwd=a.firefox,
                env=env,
                stdout=logf,
                stderr=subprocess.STDOUT,
                check=False,
            )
    finally:
        if sampler:
            sampler.stop()
    elapsed = time.time() - t0
    if sampler:
        rows = sampler.rows
        while rows and rows[-1][2] == 0:
            rows.pop()
        os.makedirs(os.path.join(a.out, "samples"), exist_ok=True)
        with open(samples_path(a.out, tag), "w", newline="") as f:
            w = csv.writer(f)
            w.writerow(["t_s", "footprint_mb", "processes"])
            w.writerows((t, f"{mb:.3f}", n) for t, mb, n in rows)
    with open(logpath, errors="replace") as f:
        crashed = "PROCESS-CRASH" in f.read()
    report = checkpoint_report(results, a.checkpoint)
    rec = {
        "ok": report is not None and not crashed,
        "returncode": p.returncode,
        "elapsed_s": round(elapsed, 1),
        "checkpoint": a.checkpoint,
    }
    if crashed:
        rec["crashed"] = True
    if report:
        rec["report"] = os.path.relpath(report, a.out)
        rec["metrics"] = report_metrics(report)
    return rec


def rescore(a, rec):
    """rec with its checkpoint, ok, report and metrics redone for a.checkpoint."""
    results = os.path.join(a.out, "reports", f"{rec['build']}-r{rec['round']}")
    report = checkpoint_report(results, a.checkpoint)
    rec = {k: v for k, v in rec.items() if k not in ("report", "metrics")}
    rec["checkpoint"] = a.checkpoint
    rec["ok"] = report is not None and not rec.get("crashed", False)
    if report:
        rec["report"] = os.path.relpath(report, a.out)
        rec["metrics"] = report_metrics(report)
    return rec


def timeline(recs, builds, path):
    """Writes path with one row per sample time and one column per build, each
    cell the median footprint over that build's good runs still running at
    that time. Returns False when no run has samples."""
    data = {b: collections.defaultdict(list) for b in builds}
    found = False
    for r in recs:
        sp = samples_path(os.path.dirname(path), f"{r['build']}-r{r['round']}")
        if not r["ok"] or r["build"] not in data or not os.path.exists(sp):
            continue
        found = True
        with open(sp) as f:
            for row in csv.DictReader(f):
                data[r["build"]][float(row["t_s"])].append(float(row["footprint_mb"]))
    if not found:
        return False
    times = sorted({t for d in data.values() for t in d})
    with open(path, "w", newline="") as f:
        w = csv.writer(f)
        w.writerow(["t_s"] + builds)
        for t in times:
            w.writerow(
                [f"{t:g}"]
                + [
                    f"{statistics.median(data[b][t]):.3f}" if data[b][t] else ""
                    for b in builds
                ]
            )
    return True


def summarize(recs, builds, path):
    data = collections.defaultdict(lambda: collections.defaultdict(list))
    for r in recs:
        if r["ok"]:
            for m, v in r["metrics"].items():
                data[r["build"]][m].append(v)
    with open(path, "w", newline="") as f:
        w = csv.writer(f)
        w.writerow(["allocator"] + METRICS)
        for b in builds:
            w.writerow(
                [b]
                + [
                    f"{statistics.median(data[b][c]):.3f}" if data[b][c] else ""
                    for c in METRICS
                ]
            )
    width = max(len(b) for b in builds)
    print(f"{'allocator':{width}s} " + " ".join(f"{c:>17s}" for c in METRICS))
    for b in builds:
        cells = []
        for c in METRICS:
            xs = data[b][c]
            cells.append(
                f"{statistics.median(xs):11.1f} (n={len(xs):2d})" if xs else " " * 17
            )
        print(f"{b:{width}s} " + " ".join(cells))


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--rounds", type=int, default=3)
    ap.add_argument("--builds", help="comma-separated subset of: " + ",".join(BUILDS))
    ap.add_argument("--out", help="default results/awsy-<timestamp>")
    ap.add_argument("--firefox", default=FIREFOX, help="checkout holding the objdirs")
    ap.add_argument(
        "--checkpoint",
        default="TabsOpenForceGC",
        help="memory report to read (default TabsOpenForceGC)",
    )
    ap.add_argument(
        "--quick",
        action="store_true",
        help="pass --quick to awsy-test (3 pages, short waits)",
    )
    ap.add_argument(
        "--web-root",
        help="awsy-test web root, where the tp6 recordings are downloaded "
        "once for all builds (default: obj-host-opt/_tests/awsy/html)",
    )
    ap.add_argument(
        "--sample-interval",
        type=float,
        default=1.0,
        help="seconds between footprint samples of the running Firefox; "
        "0 turns sampling off (default 1)",
    )
    ap.add_argument(
        "--awsy-arg",
        action="append",
        default=[],
        help="extra argument for ./mach awsy-test (repeatable)",
    )
    ap.add_argument(
        "--rescore",
        action="store_true",
        help="run nothing; reread the reports for --checkpoint, then rewrite "
        "raw.jsonl and awsy.csv",
    )
    a = ap.parse_args()

    builds = a.builds.split(",") if a.builds else list(BUILDS)
    for b in builds:
        if b not in BUILDS:
            sys.exit(f"unknown build {b}")
    a.out = os.path.abspath(
        a.out or os.path.join(HERE, "results", f"awsy-{time.strftime('%Y%m%d-%H%M')}")
    )
    a.web_root = os.path.abspath(
        a.web_root
        or os.path.join(a.firefox, BUILDS["baseline"][0], "_tests", "awsy", "html")
    )
    os.makedirs(os.path.join(a.out, "logs"), exist_ok=True)
    raw_path = os.path.join(a.out, "raw.jsonl")
    recs = []
    if os.path.exists(raw_path):
        with open(raw_path) as f:
            recs = [json.loads(l) for l in f if l.strip()]

    if a.rescore:
        recs = [rescore(a, r) for r in recs]
        tmp = raw_path + ".tmp"
        with open(tmp, "w") as f:
            for r in recs:
                f.write(json.dumps(r) + "\n")
        os.replace(tmp, raw_path)
    else:
        other = {r.get("checkpoint") for r in recs} - {a.checkpoint}
        if other:
            sys.exit(
                f"{raw_path} has runs scored for {', '.join(map(str, other))}; "
                f"run with --rescore --checkpoint {a.checkpoint} first"
            )
        for b in builds:
            if not os.access(exe_path(a, b), os.X_OK):
                sys.exit(f"{b}: no build at {exe_path(a, b)}")
        done = {(r["build"], r["round"]) for r in recs}
        for r in range(a.rounds):
            k = r % len(builds)
            for b in builds[k:] + builds[:k]:
                if (b, r) in done:
                    continue
                tag = f"{b}-r{r}"
                rec = {
                    "build": b,
                    "round": r,
                    "time": datetime.datetime.now().isoformat(timespec="seconds"),
                }
                rec.update(run_awsy(a, b, tag))
                with open(raw_path, "a") as f:
                    f.write(json.dumps(rec) + "\n")
                recs.append(rec)
                log(
                    f"{tag} {'ok' if rec['ok'] else 'FAILED, see logs/' + tag + '.log'}"
                    f" ({rec['elapsed_s']} s)"
                )

    failed = collections.Counter(r["build"] for r in recs if not r["ok"])
    for b, n in failed.items():
        print(f"warning: {b}: {n} failed runs (left out)")
    csv_path = os.path.join(a.out, "awsy.csv")
    summarize([r for r in recs if r["build"] in builds], builds, csv_path)
    print(f"\nwrote {csv_path}")
    timeline_path = os.path.join(a.out, "footprint-timeline.csv")
    if timeline(recs, builds, timeline_path):
        print(f"wrote {timeline_path}")


if __name__ == "__main__":
    main()
