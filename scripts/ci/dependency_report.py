"""Build and retain an Episteme dependency report for each Maven reactor project."""

import argparse
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile

import maven_inventory
import osv_snapshot


EXIT_CODES = {"clear": 0, "invalid": 2, "matches": 3, "incomplete": 4, "stale": 5}
RUN_ERRORS = (OSError, ValueError, RuntimeError, KeyError, TypeError, subprocess.SubprocessError)


def tool_output(args, cwd):
    result = subprocess.run(args, cwd=cwd, capture_output=True, text=True, timeout=30)
    if result.returncode != 0:
        raise RuntimeError(f"{args[0]} exited {result.returncode} while recording build provenance")
    return result.stdout.strip() or result.stderr.strip()


def module_report(repo, jar, tree, destination, advisories):
    command = ["java", "-jar", str(jar), "dependencies", "--tree", str(tree)]
    if advisories is not None:
        command.extend(["--advisories", str(advisories), "--fail-on-match"])
    result = subprocess.run(command, cwd=repo, capture_output=True, timeout=180)
    if result.returncode not in (0, 3, 4):
        error = result.stderr.decode("utf-8", errors="replace").strip()[-1000:]
        raise RuntimeError(f"Dependency reporting exited {result.returncode}: {error}")

    report = json.loads(result.stdout)
    inventory = report["inventory"]["dependencies"]
    if not isinstance(inventory, list):
        raise ValueError("Invalid scanner inventory")
    if advisories is None:
        if result.returncode != 0 or report["advisories"] is not None:
            raise ValueError("Invalid inventory-only scanner result")
        findings, warnings = [], []
        status = "inventory_only"
    else:
        findings = report["advisories"]["findings"]
        warnings = report["advisories"]["warnings"]
        expected = 3 if findings else 4 if warnings else 0
        if not isinstance(findings, list) or not isinstance(warnings, list) or result.returncode != expected:
            raise ValueError("Inconsistent advisory scanner result")
        status = "incomplete" if warnings else "matches" if findings else "clear"

    destination.write_bytes(result.stdout)
    return {"status": status, "dependencies": len(inventory),
            "matches": len(findings), "warnings": len(warnings)}


def run_report(repo, jar, output, *, build=False, archive=None, published_at=None, max_age_hours=72):
    manifest = {
        "schema_version": 1,
        "started_at": datetime.now(timezone.utc).isoformat(),
        "status": "invalid",
        "build": {"maven_verify_requested": build},
        "snapshot_request": {
            "source": archive.name if archive else osv_snapshot.OSV_URL,
            "supplied_publication_time": published_at,
            "max_age_hours": max_age_hours,
        },
        "snapshot": None, "modules": [], "errors": [],
    }
    try:
        provenance = manifest["build"]
        provenance["revision"] = tool_output(["git", "rev-parse", "HEAD"], repo)
        provenance["reactor_path"] = tool_output(["git", "rev-parse", "--show-prefix"], repo) or "."
        provenance["dirty"] = bool(tool_output(["git", "status", "--porcelain"], repo))
        provenance["maven"] = tool_output(["mvn", "-B", "-Dstyle.color=never", "--version"], repo)
        provenance["java"] = tool_output(["java", "-version"], repo)
        if build:
            subprocess.run(["mvn", "-B", "-Dstyle.color=never", "clean", "verify"],
                           cwd=repo, check=True, timeout=900)
            provenance["maven_verify_completed"] = True

        # Maven clean may have removed an output directory underneath target/.
        output.mkdir(parents=True, exist_ok=True)
        trees = output / "trees"
        reports = output / "reports"
        trees.mkdir()
        reports.mkdir()
        modules = maven_inventory.capture(repo, trees)
        if not modules:
            raise ValueError("Maven produced no module trees")
        with jar.open("rb") as binary:
            manifest["build"]["scanner_sha256"] = hashlib.file_digest(binary, "sha256").hexdigest()

        with tempfile.TemporaryDirectory(prefix="episteme-osv-") as temp:
            snapshot_root = Path(temp)
            advisories = None
            try:
                snapshot = osv_snapshot.acquire(snapshot_root, archive=archive, published_at=published_at,
                                                max_age_hours=max_age_hours)
                manifest["snapshot"] = snapshot
                if snapshot["status"] == "fresh":
                    advisories = snapshot_root / "advisories"
                elif snapshot["status"] != "stale":
                    raise ValueError("Unknown snapshot freshness status")
            except RUN_ERRORS as failure:
                manifest["errors"].append(f"Advisory snapshot: {failure}")

            for index, captured in enumerate(modules):
                module = {"module_path": captured["module_path"], "tree": f"trees/{captured['tree']}"}
                manifest["modules"].append(module)
                tree = trees / captured["tree"]
                destination = reports / f"module-{index:03}.json"
                try:
                    with tree.open("rb") as source:
                        module["tree_sha256"] = hashlib.file_digest(source, "sha256").hexdigest()
                    module.update(module_report(repo, jar, tree, destination, advisories))
                    module["report"] = destination.relative_to(output).as_posix()
                except RUN_ERRORS as failure:
                    module["status"] = "invalid"
                    manifest["errors"].append(f"Module {module['module_path']}: {failure}")
    except RUN_ERRORS as failure:
        manifest["errors"].append(str(failure))

    statuses = {module["status"] for module in manifest["modules"]}
    if manifest["errors"]:
        status = "invalid"
    elif manifest["snapshot"]["status"] == "stale":
        status = "stale"
    elif "incomplete" in statuses:
        status = "incomplete"
    elif "matches" in statuses:
        status = "matches"
    else:
        status = "clear"

    manifest["status"] = status
    output.mkdir(parents=True, exist_ok=True)
    (output / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    return status


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", type=Path, default=Path.cwd())
    parser.add_argument("--jar", type=Path, required=True, help="Scanner JAR path relative to --repo or absolute")
    parser.add_argument("--output", type=Path, required=True, help="New output directory")
    parser.add_argument("--build", action="store_true", help="Run Maven clean verify before scanning")
    parser.add_argument("--archive", type=Path, help="Optional local Maven OSV ZIP snapshot")
    parser.add_argument("--published-at", help="UTC publication date required for a local archive")
    parser.add_argument("--max-age-hours", type=int, default=72)
    args = parser.parse_args()
    repo, output = args.repo.resolve(), args.output.absolute()
    jar = (repo / args.jar).resolve()
    if bool(args.archive) != bool(args.published_at) or args.max_age_hours <= 0:
        parser.error("--archive and --published-at must be supplied together, and --max-age-hours must be positive")
    if output.exists() or output.is_symlink():
        parser.error("--output must be a new directory")
    try:
        output.mkdir(parents=True)
        status = run_report(repo, jar, output, build=args.build, archive=args.archive,
                            published_at=args.published_at, max_age_hours=args.max_age_hours)
    except OSError as failure:
        parser.exit(2, f"Dependency reporting failed: {failure}\n")
    print(f"Dependency reporting: {status}. See {output / 'manifest.json'}")
    return EXIT_CODES[status]


if __name__ == "__main__":
    raise SystemExit(main())
