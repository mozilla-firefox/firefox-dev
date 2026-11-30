# This Source Code Form is subject to the terms of the Mozilla Public
# License, v. 2.0. If a copy of the MPL was not distributed with this
# file, You can obtain one at http://mozilla.org/MPL/2.0/.

import pytest
from mozunit import main
from taskcluster.exceptions import TaskclusterRestFailure

from gecko_taskgraph.util import ab

BASE_REVISION = "ba5eba5e" * 5
GRAPH_CONFIG = {"project-repo-param-prefix": "", "trust-domain": "gecko"}


def params(config):
    return {"project": "firefox-dev", "try_task_config": {"ab": config}}


def not_found():
    return TaskclusterRestFailure("not found", None, status_code=404)


def test_waits_for_the_base_decision_task(mocker):
    find = mocker.patch.object(
        ab, "find_decision_task", side_effect=[not_found(), "basedecisiontid"]
    )
    sleep = mocker.patch.object(ab.time, "sleep")
    get_artifact = mocker.patch.object(
        ab,
        "get_artifact",
        return_value={
            "build-linux64-shippable/opt": "basebuildtid",
            "test-linux2404-64/opt-foo": "testtid",
        },
    )
    p = params({"base-revision": BASE_REVISION})

    ab.resolve_ab_base_builds(p, GRAPH_CONFIG)

    assert p["try_task_config"]["ab"]["base-builds"] == {
        "build-linux64-shippable/opt": "basebuildtid"
    }
    assert find.call_args.args[0] == {
        "project": "firefox-dev",
        "head_rev": BASE_REVISION,
    }
    assert sleep.call_count == 1
    get_artifact.assert_called_once_with(
        "basedecisiontid", "public/label-to-taskid.json"
    )


def test_keeps_recorded_base_builds(mocker):
    find = mocker.patch.object(ab, "find_decision_task")
    p = params({"base-revision": BASE_REVISION, "base-builds": {"b": "t"}})
    ab.resolve_ab_base_builds(p, GRAPH_CONFIG)
    find.assert_not_called()


def test_times_out(mocker):
    mocker.patch.object(ab, "find_decision_task", side_effect=not_found())
    mocker.patch.object(ab.time, "sleep")
    mocker.patch.object(
        ab.time, "monotonic", side_effect=[0, 0, ab.BASE_DECISION_TIMEOUT]
    )
    with pytest.raises(Exception, match="Timed out waiting"):
        ab.resolve_ab_base_builds(
            params({"base-revision": BASE_REVISION}), GRAPH_CONFIG
        )


if __name__ == "__main__":
    main()
