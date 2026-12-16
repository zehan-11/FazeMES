"""Create a clean, loopback-only FazeMES lab using repository SQL, never the live database."""
import json
import re
import secrets
import subprocess
from pathlib import Path

from build import LAB, ROOT, backend, frontend, setup

HERE = Path(__file__).resolve().parent
SCHEMA = "fazemes_ops"
PORT = 3326
TENANT = "运维测试工厂"
USERS = ("opsadmin", "opsviewer", "opsguest")


def new_identities():
    # Same encoder as the project. Only stdin carries passwords, never process arguments.
    repo = Path.home() / ".m2/repository/org/springframework/security/spring-security-crypto"
    jars = sorted(repo.glob("6.*/spring-security-crypto-6.*.jar"))
    if not jars:
        raise RuntimeError("Spring Security crypto JAR not found in local Maven cache")
    helper = LAB / "Hash.java"
    helper.write_text("""import org.springframework.security.crypto.bcrypt.BCrypt;
class Hash {
    public static void main(String[] args) {
        new java.util.Scanner(System.in).forEachRemaining(s ->
            System.out.println(BCrypt.hashpw(s, BCrypt.gensalt())));
    }
}
""", encoding="ascii")
    # AuthLoginReqVO accepts at most 16 characters. 12 random bytes encode to exactly 16.
    accounts = {user: secrets.token_urlsafe(12) for user in USERS}
    hashes = subprocess.check_output(["java", "-cp", jars[-1], helper],
                                     input="\n".join(accounts.values()), text=True).splitlines()
    if len(hashes) != len(USERS) or not all(h.startswith("$2") for h in hashes):
        raise RuntimeError("Password encoder failed")
    return accounts, hashes


def demo_config():
    directory = LAB / "redis-demo"
    config = LAB / "demo-redis.conf"
    if directory.is_symlink() or directory.is_junction() or config.is_symlink():
        raise RuntimeError("Refusing redirected demo paths")
    directory.mkdir(exist_ok=True)
    if not config.exists():
        with config.open("x", encoding="utf-8") as out:
            out.write(f"""bind 127.0.0.1
protected-mode yes
port 6397
requirepass {secrets.token_hex(24)}
dir "{directory.as_posix()}"
save ""
appendonly no
""")


def prepare():
    if any((LAB / name).exists() for name in ("mysql", "accounts.local.json", "init.sql")):
        raise RuntimeError("Existing data or incomplete setup. Nothing will be overwritten.")
    accounts, hashes = new_identities()
    root, db, redis = (secrets.token_hex(24) for _ in range(3))
    (LAB / "redis").mkdir(exist_ok=True)
    (LAB / "redis.conf").write_text(f"""bind 127.0.0.1
protected-mode yes
port 6396
requirepass {redis}
dir "{LAB.as_posix()}/redis"
save ""
appendonly no
""", encoding="utf-8")
    (LAB / "init.sql").write_text(f"""ALTER USER 'root'@'localhost' IDENTIFIED BY '{root}';
CREATE DATABASE {SCHEMA} CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE USER 'ops'@'127.0.0.1' IDENTIFIED BY '{db}';
GRANT SELECT, INSERT, UPDATE, DELETE ON {SCHEMA}.* TO 'ops'@'127.0.0.1';
""", encoding="ascii")
    for user, password in (("root", root), ("ops", db)):
        (LAB / f"{user}.ini").write_text(
            f"[client]\nprotocol=tcp\nhost=127.0.0.1\nport={PORT}\nuser={user}\npassword={password}\n"
            "default-character-set=utf8mb4\n", encoding="ascii")
    profile = {
        "server": {"address": "127.0.0.1", "port": 48086},
        "fazemes": {"ops": {"enabled": True, "instance-id": "ops-local-01"}},
        "mes": {"dv": {"tasks": {"enabled": False}}},
        "spring": {
            "quartz": {"auto-startup": False},
            "autoconfigure": {"exclude": ["cn.iocoder.yudao.framework.banner.config.YudaoBannerAutoConfiguration"]},
            "datasource": {"dynamic": {"primary": "master", "datasource": {"master": {
                "name": SCHEMA, "username": "ops", "password": db,
                "url": f"jdbc:mysql://127.0.0.1:{PORT}/{SCHEMA}?useSSL=false&serverTimezone=Asia/Shanghai"
                       "&allowPublicKeyRetrieval=true&nullCatalogMeansCurrent=true&rewriteBatchedStatements=true"}}}},
            "data": {"redis": {"host": "127.0.0.1", "port": 6396, "database": 0, "password": redis}},
            "boot": {"admin": {"client": {"enabled": False}}}},
        "justauth": {"enabled": False},
        "wx": {k: {"appid": "ops-disabled", "secret": "disabled"} for k in ("mp", "miniapp")},
        "yudao": {"swagger": {"title": "FazeMES", "description": "Ops", "url": "http://127.0.0.1:5186",
                              "email": "admin@example.com"},
                  "web": {"admin-ui": {"url": "http://127.0.0.1:5186"}},
                  "captcha": {"enable": False}, "security": {"mock-enable": False}, "demo": False,
                  "tenant": {"enable": True}, "api-encrypt": {"enable": False}, "access-log": {"enable": False}},
        "logging": {"file": {"name": (LAB / "logs/server.log").as_posix()}}}
    (LAB / "application-ops.yaml").write_text(json.dumps(profile, indent=2), encoding="utf-8")
    (LAB / "hashes.local.json").write_text(json.dumps(hashes), encoding="ascii")
    (LAB / "accounts.local.json").write_text(json.dumps(accounts, indent=2), encoding="ascii")


def sql(script, label="check"):
    # Every connection is constrained to the isolated instance, even if a user has MySQL defaults.
    cmd = ["mysql.exe", f"--defaults-file={LAB / 'root.ini'}", "--protocol=tcp", "--host=127.0.0.1",
           f"--port={PORT}", "--user=root", "--batch", "--skip-column-names", "--raw", SCHEMA]
    with (LAB / "logs/database.log").open("ab") as log:
        data = (script + "\n").encode("utf-8")
        result = subprocess.run(cmd, input=data, stdout=subprocess.PIPE, stderr=log)
        # Some Windows clients exit successfully with an empty pipe. Only retry a
        # single read, never an initialization script or a migration.
        statement = script.strip().removesuffix(";")
        if (result.returncode == 0 and not result.stdout.strip()
                and statement.startswith("SELECT ") and ";" not in statement):
            result = subprocess.run(cmd, input=data, stdout=subprocess.PIPE, stderr=log)
    if result.returncode:
        raise RuntimeError(f"MySQL failure in {label}, see .runtime/ops/logs/database.log")
    return result.stdout.decode("utf-8").strip()


def check_instance():
    info = sql("SELECT @@port,DATABASE(),@@datadir,@@bind_address;").split("\t")
    if len(info) != 4 or info[:2] != [str(PORT), SCHEMA] or Path(info[2]).resolve() != LAB / "mysql" or info[3] != "127.0.0.1":
        raise RuntimeError("Refusing to modify an unverified database")


def bootstrap():
    check_instance()
    if sql("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()") != "0":
        raise RuntimeError("Will not initialize over an existing database")
    # Import only schema, dictionaries and navigation. No upstream logins, token or file storage records.
    base = (ROOT / "backend/sql/mysql/ruoyi-vue-pro.sql").read_text(encoding="utf-8-sig")
    keep = {"system_dict_type", "system_dict_data", "system_menu", "system_dept", "system_post"}
    lines = []
    for line in base.splitlines():
        if line.startswith(("DROP TABLE", "USE ", "CREATE DATABASE")):
            continue
        if line.startswith("INSERT "):
            table = re.match(r"INSERT INTO .(\w+). ", line)
            if not table or table[1] not in keep:
                continue
        lines.append(line)
    sql("\n".join(lines), "system schema")
    admin, viewer, guest = json.loads((LAB / "hashes.local.json").read_text(encoding="ascii"))
    sql(f"""
INSERT INTO system_tenant (id,name,contact_user_id,contact_name,websites,package_id,expire_time,account_count,status)
VALUES (1,'{TENANT}',1,'运维管理员','127.0.0.1:5186,localhost:5186',0,'2099-12-31 23:59:59',30,0);
INSERT INTO system_users (id,username,password,nickname,status,tenant_id) VALUES
(1,'opsadmin','{admin}','运维管理员',0,1),(2,'opsviewer','{viewer}','运维观察员',0,1),(3,'opsguest','{guest}','普通用户',0,1);
INSERT INTO system_role (id,name,code,sort,data_scope,status,type,tenant_id)
VALUES (1,'超级管理员','super_admin',1,1,0,1,1),(2,'运维观察员','ops_viewer',2,5,0,2,1);
INSERT INTO system_user_role (user_id,role_id,tenant_id) VALUES (1,1,1),(2,2,1);
INSERT INTO system_oauth2_client (client_id,secret,name,logo,status,access_token_validity_seconds,
refresh_token_validity_seconds,redirect_uris,authorized_grant_types)
VALUES ('default','{secrets.token_hex(24)}','运维测试','',0,1800,86400,'[]','["password","refresh_token"]');
UPDATE system_menu SET status=IF(path IN ('/mes','/system','/infra'),0,1) WHERE parent_id=0;
""", "test identities")
    for name in ("mes_schema.sql", "mes_seed.sql"):
        sql((ROOT / "database/init" / name).read_text(encoding="utf-8-sig"), name)
    migrations = sorted((ROOT / "database/migrations").glob("*.sql"), key=lambda p: p.stem)
    # Preserve deploy/apply-migrations.ps1 dependency ordering.
    product = next(p for p in migrations if p.stem == "20261018_broky_product")
    migrations.remove(product)
    after = next(i for i, p in enumerate(migrations) if p.stem == "20261018_controlled_sop")
    migrations.insert(after + 1, product)
    for migration in migrations:
        script = migration.read_text(encoding="utf-8-sig").replace("USE `yudao_mes`;", "")
        if re.search(r"^\s*(USE\s+|CREATE DATABASE|DROP DATABASE)", script, re.I | re.M):
            raise RuntimeError(f"Unexpected database switch in {migration.name}")
        sql(script, migration.name)
    sql(f"UPDATE system_tenant SET name='{TENANT}', websites='127.0.0.1:5186,localhost:5186' WHERE id=1;")
    (LAB / "initialized").touch()


def migrate():
    check_instance()
    if not (LAB / "initialized").exists():
        raise RuntimeError("Incomplete initialization. Check database.log before restarting.")
    for name in ("schema.sql", "menu.sql", "services.sql", "alerts.sql"):
        sql((HERE / name).read_text(encoding="utf-8"), name)
    # Only the new lab's restricted observer gets these explicit grants. No existing roles are changed.
    sql("""INSERT INTO system_role_menu (tenant_id,role_id,menu_id,creator,updater)
SELECT r.tenant_id,r.id,m.id,'ops','ops' FROM system_role r JOIN system_menu m ON m.id IN (2,981600)
WHERE r.code='ops_viewer' AND r.tenant_id=1 AND r.deleted=0
AND NOT EXISTS(SELECT 1 FROM system_role_menu rm WHERE rm.role_id=r.id AND rm.menu_id=m.id
AND rm.tenant_id=r.tenant_id AND rm.deleted=0);""", "observer grants")
    if sql("SELECT COUNT(*) FROM system_menu WHERE id BETWEEN 981600 AND 981606 AND deleted=0 AND status=0") != "7":
        raise RuntimeError("Operations menu registration failed")


if __name__ == "__main__":
    import sys

    setup()
    task = sys.argv[1]
    if task == "build":
        print(json.dumps({"backend": str(backend()), "frontend": str(frontend())}))
    elif task in ("backend", "frontend"):
        print(backend() if task == "backend" else frontend())
    elif task != "setup":
        {"prepare": prepare, "bootstrap": bootstrap, "check": check_instance, "migrate": migrate,
         "demo": demo_config}[task]()
