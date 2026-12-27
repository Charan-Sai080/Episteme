"""Capture resolved dependency trees from the selected Maven reactor."""

import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile


_CAPTURE_DIR = "EPISTEME_CI_MAVEN_CAPTURE_DIR"
_CAPTURE_REPO = "EPISTEME_CI_MAVEN_CAPTURE_REPO"
_CAPTURE_HELPER = "EPISTEME_CI_MAVEN_CAPTURE_HELPER"
_TREE_GOAL = "org.apache.maven.plugins:maven-dependency-plugin:3.8.1:tree"
_EXEC_GOAL = "org.codehaus.mojo:exec-maven-plugin:3.6.4:exec"


def capture(repo: Path, output: Path) -> list[dict[str, str]]:
    """Write one unchanged Maven JSON tree per reactor project, keyed by module path."""
    repo = repo.resolve(strict=True)
    output = output.resolve(strict=True)
    if not (repo / "pom.xml").is_file():
        raise ValueError(f"Missing reactor root POM in {repo}")
    if not output.is_dir() or any(output.iterdir()):
        raise ValueError(f"Inventory destination must be an empty directory: {output}")

    with tempfile.TemporaryDirectory(prefix="episteme-maven-capture-") as tmp:
        scratch = Path(tmp).resolve()
        env = os.environ.copy()
        env[_CAPTURE_DIR] = str(scratch)
        env[_CAPTURE_REPO] = str(repo)
        env[_CAPTURE_HELPER] = str(Path(__file__).resolve())
        callback = f"import os,runpy; runpy.run_path(os.environ['{_CAPTURE_HELPER}'], run_name='__main__')"
        command = [
            "mvn", "-B", "-ntp", "-T1", "-Dstyle.color=never",
            "package", _TREE_GOAL, _EXEC_GOAL,
            "-DskipTests", "-DoutputType=json", f"-DoutputFile={scratch / 'next.json'}",
            "-DappendOutput=false", "-Dverbose=false", f"-Dexec.executable={sys.executable}",
            f'-Dexec.args=-c "{callback}"', "-Dexec.workingdir=${project.basedir}", "-Dexec.skip=false",
        ]
        try:
            result = subprocess.run(command, cwd=repo, env=env, stdout=subprocess.PIPE,
                                    stderr=subprocess.STDOUT, text=True, errors="replace", timeout=900)
        except subprocess.TimeoutExpired as failure:
            raise RuntimeError("Maven reactor capture timed out") from failure
        if result.returncode != 0:
            callback_error = scratch / "capture-error.txt"
            detail = (callback_error.read_text(encoding="utf-8") if callback_error.is_file()
                      else "\n".join(result.stdout.splitlines()[-32:]))
            raise RuntimeError(f"Maven reactor capture failed (exit {result.returncode}):\n{detail}")

        manifest = scratch / "modules.jsonl"
        if not manifest.is_file() or (scratch / "next.json").exists():
            raise RuntimeError("Maven reactor did not capture a dependency tree for each project")
        modules: dict[str, Path] = {}
        for index, line in enumerate(manifest.read_text(encoding="utf-8").splitlines()):
            module_path = json.loads(line)
            tree = scratch / f"capture-{index}.json"
            if module_path in modules or not tree.is_file():
                raise RuntimeError(f"Inconsistent reactor capture for module {module_path}")
            modules[module_path] = tree
        if "." not in modules:
            raise RuntimeError("Maven reactor capture is missing the root project")

        files = []
        for index, module_path in enumerate(sorted(modules)):
            name = f"module-{index:03d}.json"
            shutil.copyfile(modules[module_path], output / name)
            files.append({"module_path": module_path, "tree": name})
        return files


def _record_reactor_module() -> None:
    # Maven runs this immediately after generating the tree in each project.
    # The single-threaded reactor gives one writer exclusive use of next.json.
    repo = Path(os.environ[_CAPTURE_REPO])
    scratch = Path(os.environ[_CAPTURE_DIR])
    try:
        module = Path.cwd().resolve().relative_to(repo)
    except ValueError as failure:
        raise ValueError("Maven reactor module is outside the repository") from failure
    next_tree = scratch / "next.json"
    if next_tree.is_symlink() or not next_tree.is_file():
        raise ValueError(f"Maven did not write a tree for module {module}")

    manifest = scratch / "modules.jsonl"
    entries = manifest.read_text(encoding="utf-8").splitlines() if manifest.exists() else []
    next_tree.rename(scratch / f"capture-{len(entries)}.json")
    with manifest.open("a", encoding="utf-8") as listing:
        listing.write(json.dumps(module.as_posix()) + "\n")


if __name__ == "__main__":
    try:
        _record_reactor_module()
    except (OSError, ValueError) as failure:
        scratch = Path(os.environ[_CAPTURE_DIR])
        (scratch / "capture-error.txt").write_text(str(failure), encoding="utf-8")
        sys.exit(1)
