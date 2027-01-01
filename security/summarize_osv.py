"""Print dependency findings without hiding the scanner exit status."""
import json
import sys
from pathlib import Path


def main():
    report = json.loads(Path(sys.argv[1]).read_text(encoding="utf-8"))
    results = report.get("results", [])
    if not isinstance(results, list):
        raise ValueError("Invalid OSV report")
    affected = 0
    for result in results:
        for entry in result.get("packages", []):
            findings = entry.get("vulnerabilities", [])
            if not findings:
                continue
            affected += 1
            package = entry["package"]
            print(f"{package['ecosystem']}: {package['name']} {package['version']}")
            for advisory in findings:
                print("  " + advisory["id"])
    print(f"Packages with reported vulnerabilities: {affected}")
    # The workflow separately preserves OSV's original exit code.


if __name__ == "__main__":
    main()
