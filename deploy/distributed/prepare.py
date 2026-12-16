"""Assemble Docker build contexts from local release builds. Never connect to a database."""
from hashlib import sha256
from pathlib import Path
from shutil import copy2, copytree

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
OUT = HERE / ".build"


def migrations():
    path = ROOT / "database/migrations"
    files = sorted(path.glob("*.sql"), key=lambda f: f.stem)
    # Same ordering rule as deploy/apply-migrations.ps1.
    sop = path / "20261018_controlled_sop.sql"
    files.remove(sop)
    files.insert(files.index(path / "20261018_broky_product.sql"), sop)
    return files


def prepare():
    for service, jar in {
        "server": "backend/yudao-server/target/yudao-server.jar",
        "statistics": "backend/fazemes-statistics-service/target/fazemes-statistics.jar",
    }.items():
        directory = OUT / service
        directory.mkdir(parents=True, exist_ok=True)
        copy2(ROOT / jar, directory / "app.jar")
        copy2(HERE / "Dockerfile", directory / "Dockerfile")
    copytree(ROOT / "frontend/dist-prod", OUT / "web/site", dirs_exist_ok=True)
    copy2(HERE / "default.conf", OUT / "web/default.conf")
    copy2(HERE / "web.Dockerfile", OUT / "web/Dockerfile")

    # Only Docker's first-run initializer for a new, isolated MySQL volume reads this file.
    init = OUT / "init"
    init.mkdir(exist_ok=True)
    with (init / "bootstrap.sql").open("wb") as sql:
        for name in ("backend/sql/mysql/ruoyi-vue-pro.sql", "database/init/mes_schema.sql",
                     "database/init/mes_seed.sql"):
            sql.write((ROOT / name).read_bytes().removeprefix(b"\xef\xbb\xbf") + b"\n")
        sql.write(b"CREATE TABLE IF NOT EXISTS fazemes_schema_migration (name VARCHAR(255) PRIMARY KEY,"
                  b"sha256 CHAR(64) NOT NULL, applied_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP);\n")
        for path in migrations():
            content = path.read_bytes()
            sql.write(content.removeprefix(b"\xef\xbb\xbf") + b"\n")
            sql.write(("INSERT INTO fazemes_schema_migration(name,sha256) VALUES "
                       f"('{path.name}','{sha256(content).hexdigest()}');\n").encode())
    print("Prepared server, statistics, web and isolated first-run SQL.")


if __name__ == "__main__":
    prepare()
