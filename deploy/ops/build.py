"""Offline builds in isolated, content-addressed directories. Never use an old checkout or JAR."""
import hashlib
import os
import subprocess
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
LAB = ROOT / ".runtime/ops"


def setup():
    for path in (ROOT / ".runtime", LAB, LAB / "logs", LAB / "mysql", LAB / "redis", LAB / "src"):
        if path.is_symlink() or path.is_junction():
            raise RuntimeError(f"Refusing redirected runtime path: {path}")
    (LAB / "logs").mkdir(parents=True, exist_ok=True)


def snapshot(module):
    setup()
    def git(*args):
        return subprocess.check_output(["git", "-c", "core.longpaths=true", *args, "-z", "--", module], cwd=ROOT)

    # Export the existing index without changing it. Overlay working edits and new, non-ignored sources.
    index = git("ls-files", "--stage")
    entries = {row.split(b"\t", 1)[1]: row for row in index.split(b"\0") if row}
    dirty = set((git("diff-files", "--name-only") + git("ls-files", "--others", "--exclude-standard")).split(b"\0"))
    dirty.discard(b"")
    overlay = {}
    for raw in sorted(dirty):
        name = raw.decode("utf-8")
        path = ROOT / name
        if path.exists():
            if not path.is_file() or not path.resolve().is_relative_to(ROOT / module):
                raise RuntimeError(f"Invalid build input: {name}")
            overlay[name] = path.read_bytes()
            # Use the same source identity before and after staging a working edit.
            blob = subprocess.check_output(["git", "hash-object", "--path=" + name, "--stdin"],
                                           cwd=ROOT, input=overlay[name]).strip()
            mode = entries[raw].split(b" ", 1)[0] if raw in entries else b"100644"
            entries[raw] = mode + b" " + blob + b" 0\t" + raw
        else:
            entries.pop(raw, None)
    digest = hashlib.sha256(b"".join(entries[name] + b"\0" for name in sorted(entries)))
    target = LAB / "src" / digest.hexdigest()[:12] / module
    if not (target.parent / "copied").is_file():
        target.mkdir(parents=True, exist_ok=True)
        paths = [row.split(b"\t", 1)[1] for row in index.split(b"\0") if row]
        subprocess.run(["git", "-c", "core.longpaths=true", "checkout-index", "-z", "--stdin",
                        "--prefix=" + target.parent.as_posix() + "/"], cwd=ROOT, check=True,
                       input=b"".join(p + b"\0" for p in paths if p not in dirty))
        for name, content in overlay.items():
            dest = target.parent / name
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(content)
        (target.parent / "copied").touch()
    return target


def backend():
    src = snapshot("backend")
    jar = src / "yudao-server/target/yudao-server.jar"
    if not jar.is_file() or not (src.parent / "built").is_file():
        mvn = ROOT / ".runtime/tools/apache-maven-3.9.11/bin/mvn.cmd"
        log = LAB / "logs/maven.log"
        print("Packaging the isolated backend (offline)...", flush=True)
        with log.open("wb") as out:
            subprocess.run([str(mvn) if mvn.exists() else "mvn.cmd", "-B", "-ntp", "-o", "-s",
                            ROOT / "deploy/maven-local-settings.xml", "-Pops-log4j2", "-pl", "yudao-server", "-am",
                            "package", "-DskipTests", "-T", "2"], cwd=src, stdout=out, stderr=subprocess.STDOUT, check=True)
        if not jar.is_file():
            raise RuntimeError(f"Missing packaged backend, check {log}")
        (src.parent / "built").touch()
    with zipfile.ZipFile(jar) as bundle:
        paths = bundle.namelist()
        libs = [Path(name).name for name in paths if name.startswith("BOOT-INF/lib/")]
        if (any(name.startswith(("logback-", "log4j-to-slf4j-")) for name in libs)
                or not all(any(name.startswith(prefix) for name in libs)
                           for prefix in ("log4j-core-", "log4j-slf4j2-impl-"))
                or not any(name.endswith("/Log4j2Plugins.dat") for name in paths)
                or "BOOT-INF/classes/log4j2-spring.xml" not in paths):
            raise RuntimeError("Ops logging provider or layout missing. Check the ops-log4j2 profile.")
    return jar


def frontend():
    src = snapshot("frontend")
    deps = ROOT / "frontend/node_modules"
    if not (deps / "vite/bin/vite.js").exists():
        raise RuntimeError("Missing frontend dependencies")
    link = src / "node_modules"
    if not link.exists():
        subprocess.run(["pwsh", "-NoProfile", "-Command",
                        "New-Item -ItemType Junction -Path $env:OPS_LINK -Target $env:OPS_DEPS | Out-Null"],
                       env={**os.environ, "OPS_LINK": str(link), "OPS_DEPS": str(deps)}, check=True)
    if link.resolve() != deps.resolve():
        raise RuntimeError("Unexpected frontend dependencies")
    (src / "ops.config.ts").write_text(
        "import config from './vite.config'\n"
        "export default env => ({...config(env), cacheDir: '../vite-cache'})\n", encoding="utf-8")
    return src


if __name__ == "__main__":
    print(backend())
