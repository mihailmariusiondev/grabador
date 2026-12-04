#!/usr/bin/env python3
"""Refresh the README build, test and lint tasks from the Gradle wrapper."""
import argparse
from pathlib import Path
import re
import subprocess

ROOT = Path(__file__).resolve().parents[1]
START, END = "<!-- gradle-tasks:start -->", "<!-- gradle-tasks:end -->"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    task_list = subprocess.check_output(
        [str(ROOT / "gradlew"), "--console=plain", "-q", ":app:tasks", "--all"], cwd=ROOT, text=True
    )
    tasks = dict(re.findall(r"^(\w+)\s+-\s+(.*)$", task_list, re.M))
    rows = [f"- `./gradlew :app:{name}` — {tasks[name]}" for name in ("assembleDebug", "testDebugUnitTest", "lintDebug")]
    readme = ROOT / "README.md"
    current = readme.read_text(encoding="utf-8")
    block = "\n".join([START, *rows, END])
    updated, count = re.subn(re.escape(START) + r".*?" + re.escape(END),
                             lambda _: block, current, flags=re.S)
    if count != 1:
        parser.exit(1, "README must contain one Gradle task block.\n")
    if updated != current:
        if args.check:
            parser.exit(1, "README Gradle task list is stale. Run scripts/command-inventory.py.\n")
        readme.write_text(updated, encoding="utf-8")


if __name__ == "__main__":
    main()
