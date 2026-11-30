"""Fail-closed aggregate check. No check-write token or substitute success status."""
import json
import os
import sys

REQUIRED = {"quality", "integration", "contract"}


def evaluate(needs):
    if not isinstance(needs, dict) or set(needs) != REQUIRED:
        return False
    return all(isinstance(needs[job], dict) and needs[job].get("result") == "success" for job in REQUIRED)


def main():
    try:
        passed = evaluate(json.loads(os.environ.get("NEEDS_JSON", "")))
    except (ValueError, TypeError):
        passed = False
    print("backend-merge-gate: " + ("PASS" if passed else "FAIL (required job not successful or missing)"))
    return 0 if passed else 1


if __name__ == "__main__":
    sys.exit(main())
