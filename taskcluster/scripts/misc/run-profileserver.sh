#! /bin/bash -vex

set -x -e

echo "running as" $(id)

: NEED_XVFB     ${NEED_XVFB:=false}
: UPLOAD_PATH   ${UPLOAD_PATH:=$HOME/artifacts}
export UPLOAD_PATH

####
# Taskcluster friendly wrapper for running the profileserver
####

PGO_RUNDIR=obj-firefox/dist
export JARLOG_FILE="en-US.log"
export LLVM_PROFDATA=$MOZ_FETCHES_DIR/clang/bin/llvm-profdata

set -v

if $NEED_XVFB; then
    # run XVfb in the background
    . /builds/worker/scripts/xvfb.sh

    cleanup() {
        local rv=$?
        cleanup_xvfb
        exit $rv
    }
    trap cleanup EXIT INT

    start_xvfb '1024x768x24' 2
fi

# Move our fetched firefox into objdir/dist so the jarlog entries will match
# the paths when the final PGO stage packages the build.
mkdir -p $PGO_RUNDIR
mkdir -p $UPLOAD_PATH
mv $MOZ_FETCHES_DIR/firefox $PGO_RUNDIR
FFBIN=$(readlink -f $PGO_RUNDIR/firefox/firefox)
(
  sleep 200
  if [ ! -e $UPLOAD_PATH/profile-run-2.log ]; then
    out=$UPLOAD_PATH/hang-threads.txt
    ps -eo pid,ppid,stat,etime,comm,args > $out
    for p in /proc/[0-9]*; do
      if [ "$(readlink $p/exe 2>/dev/null)" = "$FFBIN" ]; then
        pid=${p#/proc/}
        pids="$pids $pid"
        for t in $p/task/*; do
          echo "$pid ${t##*/} $(cat $t/comm) wchan=$(cat $t/wchan 2>/dev/null) syscall=$(cat $t/syscall 2>/dev/null)" >> $out
        done
      fi
    done
    echo "SIGABRT to:$pids" >> $out
    kill -ABRT $pids
  fi
) &
./mach python build/pgo/profileserver.py --binary $PGO_RUNDIR/firefox/firefox --extended-corpus $MOZ_FETCHES_DIR/pgo-extended-corpus/ --profdata-archive $UPLOAD_PATH/profdata.tar.xz
