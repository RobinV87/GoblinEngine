"""Generate a CycloneDX component inventory from resolved runtime environments."""
import argparse
import json
from pathlib import Path
from urllib.parse import quote


def purl_part(value):
    if not isinstance(value, str) or not value:
        raise ValueError("Missing package coordinate")
    return quote(value, safe="")


def build(maven, python):
    if not maven:
        raise ValueError("Missing Maven runtime inventory")
    if not python.get("installed"):
        raise ValueError("Missing Python environment inventory")
    components = {}
    for row in maven:
        group, name, version = (row[key] for key in ("group", "name", "version"))
        purl = f"pkg:maven/{purl_part(group)}/{purl_part(name)}@{purl_part(version)}"
        components[purl] = {"type": "library", "group": group, "name": name,
                            "version": version, "purl": purl, "bom-ref": purl}
    for row in python["installed"]:
        metadata = row["metadata"]
        name, version = metadata["name"], metadata["version"]
        # pip is an installer, not part of the GoblinSync runtime.
        if name.lower() == "pip":
            continue
        import re
        normalized = re.sub(r"[-_.]+", "-", name).lower()
        purl = f"pkg:pypi/{purl_part(normalized)}@{purl_part(version)}"
        components[purl] = {"type": "library", "name": normalized, "version": version,
                            "purl": purl, "bom-ref": purl}
    if not any(key.startswith("pkg:pypi/") for key in components):
        raise ValueError("No Python runtime dependencies found")
    return {"bomFormat": "CycloneDX", "specVersion": "1.5", "version": 1,
            "components": [components[key] for key in sorted(components)]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--maven", type=Path, required=True)
    parser.add_argument("--python", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    result = build(json.loads(args.maven.read_text(encoding="utf-8")),
                   json.loads(args.python.read_text(encoding="utf-8")))
    args.output.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print(f"Inventoried {len(result['components'])} resolved runtime components")


if __name__ == "__main__":
    main()
