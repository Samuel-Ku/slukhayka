#!/usr/bin/env python3
"""Write the resolved :app runtime graph as an OSV-Scanner lockfile.

OSV-Scanner reads Gradle projects only through `gradle.lockfile` or
`gradle/verification-metadata.xml`. This repository commits neither: turning
dependency locking on would make every Renovate version bump a `--write-locks`
operation across every configuration, and the verification file is wider than
the app. Ask Gradle for the resolved `releaseRuntimeClasspath` graph instead
and emit the custom lockfile format OSV-Scanner accepts through
`--lockfile=osv-scanner:<path>`.

The graph is read from Gradle's ResolutionResult, not from resolvedArtifacts,
so the task resolves metadata without downloading jars. Configuration cache
must be off: with it on, an init-script task sees an empty project and would
report zero dependencies as if the app had none.
"""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
import tempfile
from pathlib import Path


CONFIGURATION = "releaseRuntimeClasspath"
MARKER = "OSV_DEP "
UNRESOLVED = "OSV_UNRESOLVED "

INIT_SCRIPT = """\
gradle.projectsEvaluated {
  def target = gradle.rootProject.findProject(':app')
  if (target == null) {
    throw new GradleException(':app project not found')
  }
  target.tasks.register('printOsvDependencies') {
    doLast {
      def cfg = project.configurations.getByName('__CONFIGURATION__')
      def result = cfg.incoming.resolutionResult
      def unresolved = []
      result.allDependencies.each { dependency ->
        if (dependency instanceof org.gradle.api.artifacts.result.UnresolvedDependencyResult) {
          unresolved.add("${dependency.requested.displayName}: ${dependency.failure.message}")
        }
      }
      if (!unresolved.isEmpty()) {
        unresolved.each { println "__UNRESOLVED__${it}" }
        return
      }
      def seen = new TreeSet<String>()
      result.allComponents.each { component ->
        def id = component.id
        if (id instanceof org.gradle.api.artifacts.component.ModuleComponentIdentifier) {
          seen.add("${id.group}:${id.module}:${id.version}")
        }
      }
      seen.each { println "__MARKER__${it}" }
    }
  }
}
""".replace("__CONFIGURATION__", CONFIGURATION).replace("__MARKER__", MARKER).replace(
    "__UNRESOLVED__", UNRESOLVED
)


def parse_components(output: str) -> list[tuple[str, str]]:
    """Turn the task's marker lines into sorted (group:artifact, version) pairs."""
    unresolved: list[str] = []
    components: set[tuple[str, str]] = set()
    for line in output.splitlines():
        if line.startswith(UNRESOLVED):
            unresolved.append(line[len(UNRESOLVED):].strip())
            continue
        if not line.startswith(MARKER):
            continue
        coordinate = line[len(MARKER):].strip()
        parts = coordinate.split(":")
        if len(parts) != 3 or not all(parts):
            raise ValueError(f"Unexpected dependency coordinate: {coordinate!r}")
        group, artifact, version = parts
        components.add((f"{group}:{artifact}", version))
    if unresolved:
        raise ValueError(
            "Unresolved Gradle dependencies: " + "; ".join(unresolved)
        )
    return sorted(components)


def lockfile(components: list[tuple[str, str]]) -> dict:
    """Build the OSV-Scanner custom lockfile payload for Maven coordinates."""
    return {
        "results": [
            {
                "packages": [
                    {
                        "package": {
                            "name": name,
                            "version": version,
                            "ecosystem": "Maven",
                        }
                    }
                    for name, version in components
                ]
            }
        ]
    }


def run_gradle(root: Path) -> list[tuple[str, str]]:
    """Resolve the app's release runtime graph in `root` and return its components."""
    gradlew = root / "gradlew"
    if not gradlew.is_file():
        raise FileNotFoundError(f"Gradle wrapper not found at {gradlew}")

    with tempfile.NamedTemporaryFile(
        mode="w", suffix=".gradle", encoding="utf-8", delete=False
    ) as init_file:
        init_file.write(INIT_SCRIPT)
        init_path = Path(init_file.name)

    try:
        completed = subprocess.run(
            [
                str(gradlew),
                "-I",
                str(init_path),
                ":app:printOsvDependencies",
                "--no-configuration-cache",
                "--no-daemon",
                "-q",
            ],
            cwd=root,
            text=True,
            capture_output=True,
        )
    finally:
        init_path.unlink(missing_ok=True)

    if completed.returncode != 0:
        detail = completed.stderr.strip() or completed.stdout.strip()
        raise RuntimeError(
            f"Gradle dependency resolution failed in {root} "
            f"(exit {completed.returncode}):\n{detail}"
        )
    return parse_components(completed.stdout)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--root",
        type=Path,
        default=Path(__file__).resolve().parents[1],
        help="repository root containing gradlew (default: this repository)",
    )
    parser.add_argument(
        "--output",
        type=Path,
        default=None,
        help="write the lockfile here instead of stdout",
    )
    args = parser.parse_args(argv)

    root = args.root.resolve()
    components = run_gradle(root)
    if not components:
        print(
            f"OSV dependency resolution returned no Maven components for {root}",
            file=sys.stderr,
        )
        return 1

    payload = json.dumps(lockfile(components), indent=2) + "\n"
    if args.output is None:
        sys.stdout.write(payload)
        return 0

    output = args.output
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(payload, encoding="utf-8")
    print(f"{len(components)} Maven components -> {output}", file=sys.stderr)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
