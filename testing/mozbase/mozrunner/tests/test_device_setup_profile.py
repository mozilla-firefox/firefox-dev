#!/usr/bin/env python

from types import SimpleNamespace
from unittest.mock import Mock, patch

import mozunit
from mozrunner.devices.base import Device


def make_device(tmp_path):
    remote_device = Mock()
    remote_device.is_dir.return_value = False
    remote_device.exists.return_value = False
    app_ctx = SimpleNamespace(
        device=remote_device,
        remote_profile="/remote/profile",
        remote_profiles_ini="/remote/profiles.ini",
        remote_process="org.mozilla.geckoview.test_runner",
    )
    profile_path = tmp_path / "profile"
    profile_path.mkdir()
    profile = SimpleNamespace(profile=str(profile_path))
    return Device(app_ctx, logdir=str(tmp_path), restore=False), app_ctx, profile


def test_setup_profile_skips_wait_when_application_is_stopped(tmp_path):
    device, app_ctx, profile = make_device(tmp_path)
    app_ctx.device.is_file.return_value = False
    app_ctx.device.process_exist.return_value = False

    with patch("tempfile.tempdir", str(tmp_path)), patch(
        "mozrunner.devices.base.time.sleep",
        side_effect=AssertionError("unexpected wait"),
    ):
        device.setup_profile(profile)

    app_ctx.device.process_exist.assert_called_once_with(app_ctx.remote_process)


def test_setup_profile_waits_when_application_is_running(tmp_path):
    device, app_ctx, profile = make_device(tmp_path)
    app_ctx.device.is_file.side_effect = [False, False, True, True]
    app_ctx.device.process_exist.return_value = True

    with patch("tempfile.tempdir", str(tmp_path)), patch(
        "mozrunner.devices.base.time.sleep"
    ) as sleep:
        device.setup_profile(profile)

    sleep.assert_called_once_with(1)
    app_ctx.device.pull.assert_called_once()


if __name__ == "__main__":
    mozunit.main()
