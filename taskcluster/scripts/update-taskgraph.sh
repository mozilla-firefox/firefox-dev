#!/bin/bash
# This Source Code Form is subject to the terms of the Mozilla Public
# License, v. 2.0. If a copy of the MPL was not distributed with this
# file, You can obtain one at http://mozilla.org/MPL/2.0/.

# Update the taskcluster-taskgraph pin, along with the index-task docker image
# that is copied from the taskgraph repository.
#
# Usage: taskcluster/scripts/update-taskgraph.sh <version>

set -euo pipefail

if [ $# -ne 1 ] || ! [[ "$1" =~ ^[0-9]+(\.[0-9]+)*$ ]]; then
    echo "Usage: $0 <version>" >&2
    exit 1
fi
VERSION="$1"

TOPSRCDIR="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$TOPSRCDIR"

sed -E -i "s/(taskcluster-taskgraph(\[[^]]*\])?==)[^[:space:]]+/\1${VERSION}/" \
    taskcluster/requirements.in

(
    cd taskcluster
    uv pip compile requirements.in --generate-hashes -o requirements.txt --universal --python-version 3.10 > /dev/null
)

TMPDIR="$(mktemp -d)"
trap 'rm -rf "$TMPDIR"' EXIT

INDEX_TASK=taskcluster/docker/index-task
for f in Dockerfile insert-indexes.js package.json yarn.lock; do
    curl -fsSL --retry 3 -o "$TMPDIR/$f" \
        "https://raw.githubusercontent.com/taskcluster/taskgraph/${VERSION}/${INDEX_TASK}/${f}"
done
mv "$TMPDIR"/* "$INDEX_TASK/"

git diff --stat
