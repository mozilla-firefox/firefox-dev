# This Source Code Form is subject to the terms of the Mozilla Public
# License, v. 2.0. If a copy of the MPL was not distributed with this
# file, You can obtain one at http://mozilla.org/MPL/2.0/.
"""
Add AB tasks, which run a perf test for two Firefox builds back to back on one
machine, so that machine-to-machine differences affect the comparison less.

Each task with a `supports_ab_profiles` attribute gets two AB tasks: one that runs the base build first (label and symbol suffix
"-ab") and one that runs the new build first ("-ba"). Running both orders
equally often keeps the machine warming up during the task from favouring one
build.

The new side is this push's build. The base side is the matching build of the
push that try_task_config's "ab" names, whose task id the decision task has
recorded there; see `gecko_taskgraph.util.ab`. Without "ab", both sides run
this push's build, which makes an A/A comparison.

The tasks run ``raptor_ab_script.py``; see ``mozharness/mozilla/testing/raptor_ab.py``.
"""

import json
import re
from copy import deepcopy

from taskgraph.transforms.base import TransformSequence
from taskgraph.util.taskcluster import get_artifact_url
from taskgraph.util.treeherder import join_symbol, split_symbol

from gecko_taskgraph.util.perftest import use_raptor_ab_script

transforms = TransformSequence()
task_transforms = TransformSequence()

ORDERS = {"-ab": ["base", "new"], "-ba": ["new", "base"]}
ARTIFACT_REFERENCE = re.compile(r"^<([^/>]+)/(.+)>$")
SYMBOLS_ARTIFACT_NAME = "target.crashreporter-symbols.zip"
# The dependency through which test tasks get the build under test.
BUILD_DEPENDENCY = "build"


def ab_mode(attributes):
    if attributes.get("supports_ab_profiles"):
        return "profiles"
    return None


def build_artifacts(task):
    """Return the dependency that provides the build under test, the path of
    its installer and the path of its symbols, or None if the task doesn't
    fetch symbols."""
    env = task["worker"]["env"]
    extra_config = json.loads(env["EXTRA_MOZHARNESS_CONFIG"]["artifact-reference"])
    match = ARTIFACT_REFERENCE.match(extra_config["installer_url"])
    if not match:
        raise Exception(
            f"Cannot tell which task provides {task['label']}'s installer: "
            f"{extra_config['installer_url']!r}"
        )
    upstream, installer = match.groups()
    fetches = json.loads(env["MOZ_FETCHES"]["task-reference"])
    symbols = next(
        (
            fetch["artifact"]
            for fetch in fetches
            if fetch["artifact"].endswith(SYMBOLS_ARTIFACT_NAME)
            and fetch["task"] == f"<{upstream}>"
        ),
        None,
    )
    return upstream, installer, symbols


def base_run(params, build_label, installer, symbols):
    ab = params["try_task_config"].get("ab")
    if not ab:
        return {"browser": "firefox", "description": "the same build"}
    project = ab.get("base-project") or params["project"]
    run = {
        "browser": "firefox",
        "description": f"{ab['base-revision'][:12]} ({project})",
    }
    task_id = (ab.get("base-builds") or {}).get(build_label)
    if not task_id:
        # Only fail the AB task, not the decision task: this transform also
        # sees the AB tasks that the push doesn't run.
        run["error"] = f"The base push has no {build_label} task."
        return run
    run["installer_url"] = get_artifact_url(task_id, installer)
    if symbols:
        run["symbols_url"] = get_artifact_url(task_id, symbols)
    return run


def make_ab_task(params, task, suffix, order):
    mode = ab_mode(task["attributes"])
    task = deepcopy(task)
    task["label"] += suffix
    task["run-on-projects"] = []

    attributes = task["attributes"]
    del attributes[f"supports_ab_{mode}"]
    attributes["ab_task"] = mode

    upstream, installer, symbols = build_artifacts(task)
    if upstream != BUILD_DEPENDENCY:
        raise Exception(
            f"{task['label']} takes its installer from {upstream!r}, but "
            f"add_base_build_dependency expects {BUILD_DEPENDENCY!r}."
        )
    runs = {
        "base": base_run(params, task["dependencies"][upstream], installer, symbols),
        "new": {"browser": "firefox", "description": "this push's build"},
    }
    worker = task["worker"]
    worker["env"]["RAPTOR_AB_CONFIG"] = json.dumps({"order": order, "runs": runs})
    worker["command"] = use_raptor_ab_script(worker["command"])
    # The task's allowance already has headroom over how long one run takes,
    # so doubling it covers the second run.
    worker["max-run-time"] *= 2

    # Like the symbols of the tasks they derive from, an AB profiles task's
    # symbol ends in "-p".
    group, symbol = split_symbol(task["treeherder"]["symbol"])
    task["treeherder"]["symbol"] = join_symbol(
        group, f"{symbol.removesuffix('-p')}{suffix}-p"
    )
    task["description"] = (
        f"AB {mode}, base: {runs['base']['description']}, "
        f"new: {runs['new']['description']}, run order: {','.join(order)}. "
        + task["description"]
    )
    return task


@transforms.add
def add_ab_tasks(config, tasks):
    tasks = list(tasks)
    # Derive the new tasks before yielding any task: the transforms after this
    # one modify the yielded tasks in place.
    ab_tasks = [
        make_ab_task(config.params, task, suffix, order)
        for task in tasks
        if ab_mode(task["attributes"])
        for suffix, order in ORDERS.items()
    ]
    yield from tasks
    yield from ab_tasks


@task_transforms.add
def add_base_build_dependency(config, tasks):
    """Make the AB tasks wait for their base build.

    The base build belongs to another push, so the task graph can't express
    this dependency. The optimizer adds the in-graph dependencies to the task
    definition's list rather than replacing it.
    """
    ab = config.params["try_task_config"].get("ab") or {}
    base_builds = ab.get("base-builds") or {}
    for task in tasks:
        build_label = task["dependencies"].get(BUILD_DEPENDENCY)
        base_task_id = base_builds.get(build_label)
        if task["attributes"].get("ab_task") and base_task_id:
            task["task"].setdefault("dependencies", []).append(base_task_id)
        yield task
