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
FFDIR=$(readlink -f $PGO_RUNDIR/firefox)
GDBDIR=/tmp/gdbroot
(
  set +e +x
  mkdir -p /tmp/apt/lists/partial /tmp/apt/cache/archives/partial $GDBDIR
  APTO="-o Dir::State::Lists=/tmp/apt/lists -o Dir::Cache=/tmp/apt/cache -o Debug::NoLocking=1"
  apt-get $APTO update > $UPLOAD_PATH/apt.log 2>&1
  cd /tmp/apt && apt-get $APTO download gdb libbabeltrace1 libdebuginfod1t64 libipt2 libsource-highlight4t64 libboost-regex1.83.0 libpython3.12t64 >> $UPLOAD_PATH/apt.log 2>&1
  for d in /tmp/apt/*.deb; do dpkg -x $d $GDBDIR; done
  ls $GDBDIR/usr/bin >> $UPLOAD_PATH/apt.log 2>&1
) &
(
  set +e +x
  n=0
  while sleep 15; do
    for p in /proc/[0-9]*; do
      exe=$(readlink $p/exe 2>/dev/null)
      case "$exe" in $FFDIR/*) ;; *) continue ;; esac
      pid=${p#/proc/}
      ppid=$(awk '{print $4}' $p/stat)
      [ "$ppid" = 1 ] || continue
      alive=0
      for q in /proc/[0-9]*; do [ "$(readlink $q/exe 2>/dev/null)" = "$FFDIR/firefox" ] && alive=1; done
      [ $alive = 0 ] || continue
      et=$(ps -o etimes= -p $pid)
      n=$((n+1)); out=$UPLOAD_PATH/orphan-$n-$pid.txt
      echo "exe=$exe ppid=$ppid etimes=$et" > $out
      cat $p/cmdline | tr '\0' ' ' >> $out; echo >> $out
      for t in $p/task/*; do
        echo "tid ${t##*/} $(cat $t/comm) wchan=$(cat $t/wchan 2>/dev/null) syscall=$(cat $t/syscall 2>/dev/null)" >> $out
        cat $t/stack >> $out 2>/dev/null
      done
      w=0
      while [ ! -x $GDBDIR/usr/bin/gdb ] && [ $w -lt 300 ]; do sleep 5; w=$((w+5)); done
      echo "waited ${w}s for gdb" >> $out
      if [ -x $GDBDIR/usr/bin/gdb ]; then
        LD_LIBRARY_PATH=$GDBDIR/usr/lib/x86_64-linux-gnu:$GDBDIR/lib/x86_64-linux-gnu PYTHONHOME= timeout 120 $GDBDIR/usr/bin/gdb -nx -batch -p $pid -ex "set pagination off" -ex "info threads" -ex "thread apply all bt full" >> $out 2>&1
      else
        echo "no gdb" >> $out
      fi
      kill -KILL $pid
    done
  done
) &
./mach python build/pgo/profileserver.py --binary $PGO_RUNDIR/firefox/firefox --extended-corpus $MOZ_FETCHES_DIR/pgo-extended-corpus/ --profdata-archive $UPLOAD_PATH/profdata.tar.xz
