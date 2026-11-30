# This Source Code Form is subject to the terms of the Mozilla Public
# License, v. 2.0. If a copy of the MPL was not distributed with this
# file, You can obtain one at http://mozilla.org/MPL/2.0/.
"""Find the base builds of the AB tasks that try_task_config asks for.

An AB task runs a perf test for two builds back to back on one machine. On a
push from `mach try perf --ab`, try_task_config's "ab" names the base push's
revision. The base push's decision task creates the base builds, so this push's
decision task waits for it and records the build task ids in the parameters,
where the AB tasks' transform finds them. Recording them also lets
`./mach taskgraph` reproduce this push's graph from its parameters.
"""

import logging
import time

from taskcluster.exceptions import TaskclusterRestFailure
from taskgraph.util.taskcluster import get_artifact

from .taskgraph import find_decision_task

logger = logging.getLogger(__name__)

# The base push is pushed first, so its decision task has usually finished by
# the time this one gets here. Leave plenty of the decision task's maxRunTime
# for the rest of its work.
BASE_DECISION_TIMEOUT = 10 * 60
POLL_INTERVAL = 15


def find_base_decision_task(graph_config, project, revision):
    head_rev_param = "{}head_rev".format(graph_config["project-repo-param-prefix"])
    deadline = time.monotonic() + BASE_DECISION_TIMEOUT
    while True:
        try:
            return find_decision_task(
                {"project": project, head_rev_param: revision}, graph_config
            )
        except TaskclusterRestFailure as e:
            # The index lists a decision task only once it has finished.
            if e.status_code != 404 and (e.status_code or 0) < 500:
                raise
        if time.monotonic() >= deadline:
            raise Exception(
                f"Timed out waiting for the decision task of the base push "
                f"{revision} on {project}."
            )
        logger.info(f"Waiting for the decision task of the base push {revision}.")
        time.sleep(POLL_INTERVAL)


def resolve_ab_base_builds(parameters, graph_config):
    """Record the base push's build task ids in try_task_config's "ab"."""
    config = parameters["try_task_config"].get("ab")
    if not config or "base-builds" in config:
        return
    project = config.get("base-project") or parameters["project"]
    revision = config["base-revision"]
    decision_task_id = find_base_decision_task(graph_config, project, revision)
    label_to_taskid = get_artifact(decision_task_id, "public/label-to-taskid.json")
    config["base-builds"] = {
        label: task_id
        for label, task_id in label_to_taskid.items()
        if label.startswith("build-")
    }
    logger.info(
        f"Base builds of the AB tasks, from {revision} on {project}: "
        f"{config['base-builds']}"
    )
