# Allocator AWSY runs

Runs AWSY (`./mach awsy-test`, the tp6 page set) on each allocator build
listed in `BUILDS` in `run.py`, made from the `mozconfig-*` files at the top
of the checkout, and
writes one CSV row per build. The numbers come from Firefox's own memory
reporters, so unlike `memory/bench`, mozjemalloc's MADV_FREE'd pages are purged
before resident memory is measured.

## Running

Build each objdir first (`MOZCONFIG=mozconfig-<name> ./mach build`). Then, from
anywhere:

    python3 memory/awsy/run.py                    # 3 rounds, all builds
    python3 memory/awsy/run.py --quick --rounds 1 --builds baseline,jemalloc5
    python3 memory/awsy/run.py --rescore --out results/x --checkpoint TabsOpenSettled

- Rounds: each round runs every build once, with the build order rotated between rounds.
- A full AWSY run opens all 32 tp6 pages with 15 s between tabs and takes roughly 10 minutes per build. `--quick` opens 3 pages with short waits.
- The tp6 recordings (about 1 GB) are downloaded on the first run into the web root, `obj-host-opt/_tests/awsy/html` by default (`--web-root`), and shared by all builds.
- `--checkpoint` picks the memory report to read. The default is `TabsOpenForceGC`, AWSY's "After tabs open [+30s, forced GC]".
- `--rescore` runs nothing: it rereads the reports for `--checkpoint` and rewrites `raw.jsonl` and `awsy.csv`. A normal run refuses an output dir whose `raw.jsonl` was scored for a different checkpoint.
- While each run is going, the summed phys_footprint of that build's Firefox processes is sampled every second (`--sample-interval`, 0 turns it off) into `samples/<build>-r<round>.csv`. `footprint-timeline.csv` has one row per sample time, counted from when the first Firefox process appeared, and one column per build: the median over the good runs still going at that time, empty once they have all ended.
- `--awsy-arg` passes an extra argument to `./mach awsy-test`, for example `--awsy-arg=--iterations=3`.
- Re-running with the same `--out` skips the runs already recorded, and a larger `--rounds` extends a finished run.

A run counts as good when the checkpoint's report was written and no process
crashed.

## Output

`results/awsy-<timestamp>/` (or `--out`) holds:

- `awsy.csv`: one row per build. Each column is the median over the runs, from the checkpoint's report (the last AWSY iteration's, if there are several):

  | column | meaning |
  |---|---|
  | `resident_mb` | AWSY's "Resident Memory": RSS of the main process plus USS of every child process |
  | `rss_mb` | `resident` summed over all processes; counts shared pages once per process |
  | `uss_mb` | `resident-unique` summed over all processes |
  | `footprint_mb` | `resident-phys-footprint` summed over all processes (Activity Monitor's Memory); the GPU process's share includes graphics memory |
  | `processes` | number of processes in the report |

- `footprint-timeline.csv`: `t_s` (seconds since the run's first Firefox process appeared) then one column per build, in MiB of summed phys_footprint (same measure as `footprint_mb`). AWSY restarts Firefox once during setup, so expect a dip near the start.
- `samples/<build>-r<round>.csv`: that run's samples: `t_s`, `footprint_mb`, `processes`.
- `raw.jsonl`: one line per run, with the build, round, exit status, metrics and the report used.
- `reports/<build>-r<round>/`: every memory report AWSY wrote for that run. They load in `about:memory`.
- `logs/`: the `mach awsy-test` output of each run.
