#!/usr/bin/env python3
"""Verify Telegram credentials are validated without printing secret values."""
import os
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[2]
validator = root / "Tools/ci/validate_telegram_api_credentials.sh"

with tempfile.TemporaryDirectory(prefix="rustgram-api-config-") as directory:
    env_file = Path(directory) / "github-env"

    def run(api_id, api_hash):
        env_file.write_text("")
        env = os.environ.copy()
        env.update({"GITHUB_ENV": str(env_file), "TELEGRAM_APP_ID": api_id, "TELEGRAM_APP_HASH": api_hash})
        return subprocess.run(["bash", str(validator)], env=env, capture_output=True, text=True)

    good_hash = "a" * 32
    result = run("123456", good_hash)
    assert result.returncode == 0, result.stderr
    assert env_file.read_text() == f"TELEGRAM_APP_ID=123456\nTELEGRAM_APP_HASH={good_hash}\n"

    for api_id, api_hash in (
        ("4", good_hash),
        ("", good_hash),
        ("12x", good_hash),
        ("123456", "bad"),
        ("123456", "g" * 32),
    ):
        env_file.write_text("")
        result = run(api_id, api_hash)
        assert result.returncode != 0, (api_id, api_hash, result.stdout)
        assert env_file.read_text() == "", "Invalid credentials must not be exported to Gradle"

    for missing in ("TELEGRAM_APP_ID", "TELEGRAM_APP_HASH"):
        env = os.environ.copy()
        env.update({"GITHUB_ENV": str(env_file), "TELEGRAM_APP_ID": "123456", "TELEGRAM_APP_HASH": good_hash})
        del env[missing]
        env_file.write_text("")
        result = subprocess.run(["bash", str(validator)], env=env, capture_output=True, text=True)
        assert result.returncode != 0, f"Missing {missing} must fail closed"
        assert env_file.read_text() == "", f"Missing {missing} must not be exported to Gradle"

print("Telegram API credential validation passed")
