"""Build a local-only lab from a verified FazeMES operations backup (no live DB access)."""
import gzip
import hashlib
import json
import re
import secrets
import subprocess
import tarfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
LAB = ROOT / ".runtime/stage1"
BACKUP = ROOT / ".runtime/backups/operations/ops-20261128-020000-daily-4557c6c17954.sql.gz"
SHA = "ba0f0e7f2c557e7ac398364af4c440f4c0529054e1aed290226e77862cfab36b"
SQL_SHA = "1bb4950524366a492f51c1105b215dd398364cf711f60639969d71ea6089904f"


def prepare_source():
    """Keep build artifacts, generated types and Vite cache off the demo checkout."""
    src = LAB / "src"
    if not (LAB / "src.commit").exists():
        rev = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
        subprocess.run(["git", "archive", "-o", LAB / "code.tar", rev,
                        "backend", "frontend", "deploy/maven-local-settings.xml"], cwd=ROOT, check=True)
        with tarfile.open(LAB / "code.tar") as archive:
            archive.extractall(src, filter="data")
        (LAB / "code.tar").unlink()
        (LAB / "src.commit").write_text(rev, encoding="ascii")
    (src / "frontend/stage1.config.ts").write_text(
        "import config from './vite.config'\n"
        "export default (env) => ({...config(env), cacheDir: '../../vite-cache'})\n", encoding="utf-8")


def filtered_sql():
    compressed = BACKUP.read_bytes()
    if hashlib.sha256(compressed).hexdigest() != SHA:
        raise ValueError("Unexpected operations backup")
    sql = gzip.decompress(compressed)
    if hashlib.sha256(sql).hexdigest() != SQL_SHA:
        raise ValueError("Unexpected SQL")
    # Keep the schema. Only load data needed by MES and local password login.
    tables = set(("fazemes_schema_migration system_dept system_dict_data system_dict_type "
                  "system_menu system_oauth2_client system_post system_role system_role_menu "
                  "system_tenant system_tenant_package system_user_post system_user_role system_users").split())
    for line in sql.decode("utf-8").splitlines(keepends=True):
        if line.startswith(("CREATE DATABASE ", "USE ")):
            continue
        insert = re.match(r"INSERT INTO `(\w+)` ", line)
        if line.startswith("INSERT ") and not insert:
            raise ValueError("Unrecognized INSERT in operations backup")
        if insert and insert[1] not in tables and not insert[1].startswith(
                ("mes_md_", "mes_pro_", "mes_cal_", "mes_dv_", "mes_tm_", "mes_qc_",
                 "mes_sop_", "mes_wm_", "mes_cost_")):
            continue
        yield line


def passwords():
    # Reuse Spring Security from this project's Maven cache. No demo passwords or tokens.
    crypto = Path.home() / ".m2/repository/org/springframework/security/spring-security-crypto"
    jar = crypto / "6.5.11/spring-security-crypto-6.5.11.jar"
    if not jar.is_file():
        raise FileNotFoundError(f"Missing project Maven dependency: {jar}")
    helper = LAB / "Hash.java"
    helper.write_text("""import org.springframework.security.crypto.bcrypt.BCrypt;
class Hash {
    public static void main(String[] args) {
        new java.util.Scanner(System.in).forEachRemaining(s ->
            System.out.println(BCrypt.hashpw(s, BCrypt.gensalt())));
    }
}
""", encoding="ascii")
    accounts = {user: secrets.token_hex(8) for user in ("stage1admin", "stage1guest")}
    hashes = subprocess.check_output(["java", "-cp", jar, helper],
                                     input="\n".join(accounts.values()), text=True).splitlines()
    (LAB / "accounts.local.json").write_text(json.dumps(accounts, indent=2), encoding="ascii")
    return hashes


def prepare_data():
    if (LAB / "mysql").exists() or (LAB / "accounts.local.json").exists():
        raise RuntimeError("Existing lab. Use start or restore, never initialize over it.")
    base = "".join(filtered_sql())
    admin, guest = passwords()
    root, db, redis = (secrets.token_hex(24) for _ in range(3))
    (LAB / "redis").mkdir(exist_ok=True)
    (LAB / "redis.conf").write_text(f"""bind 127.0.0.1
protected-mode yes
port 6395
requirepass {redis}
dir "{LAB.as_posix()}/redis"
save ""
appendonly no
""", encoding="utf-8")
    (LAB / "init.sql").write_text(f"""ALTER USER 'root'@'localhost' IDENTIFIED BY '{root}';
CREATE DATABASE fazemes_stage1 CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE USER 's1'@'127.0.0.1' IDENTIFIED BY '{db}';
GRANT ALL ON fazemes_stage1.* TO 's1'@'127.0.0.1';
""", encoding="ascii")
    for user, pwd in (("root", root), ("s1", db)):
        (LAB / f"{user}.ini").write_text(
            f"[client]\nprotocol=tcp\nhost=127.0.0.1\nport=3325\nuser={user}\npassword={pwd}\n"
            "default-character-set=utf8mb4\n", encoding="ascii")
    (LAB / "seed.sql").write_text(base + f"""
UPDATE system_users SET password='!', avatar='', email='', mobile='', login_ip='', login_date=NULL;
UPDATE system_users SET username='stage1admin', nickname='工单验收', password='{admin}'
 WHERE id=1 AND tenant_id=1;
INSERT INTO system_users (username,password,nickname,status,tenant_id)
 VALUES ('stage1guest','{guest}','无权限测试',0,1);
""", encoding="utf-8")
    # Local profile mirrors the app's init-local settings without importing its credentials.
    settings = {
        "server": {"address": "127.0.0.1", "port": 48085},
        "spring": {
            "quartz": {"auto-startup": False},
            "autoconfigure": {"exclude": ["cn.iocoder.yudao.framework.banner.config.YudaoBannerAutoConfiguration"]},
            "datasource": {"dynamic": {"primary": "master", "datasource": {"master": {
                "name": "fazemes_stage1", "username": "s1", "password": db,
                "url": "jdbc:mysql://127.0.0.1:3325/fazemes_stage1?useSSL=false&serverTimezone=Asia/Shanghai"
                       "&allowPublicKeyRetrieval=true&nullCatalogMeansCurrent=true&rewriteBatchedStatements=true"}}}},
            "data": {"redis": {"host": "127.0.0.1", "port": 6395, "database": 0, "password": redis}},
            "boot": {"admin": {"client": {"enabled": False}}}},
        "justauth": {"enabled": False},
        "wx": {k: {"appid": "stage1-disabled", "secret": "disabled"} for k in ("mp", "miniapp")},
        "yudao": {"swagger": {"title": "FazeMES", "description": "Stage 1", "url": "http://127.0.0.1:5185",
                              "email": "admin@example.com"},
                  "web": {"admin-ui": {"url": "http://127.0.0.1:5185"}},
                  "captcha": {"enable": False}, "security": {"mock-enable": False}, "demo": False,
                  "tenant": {"enable": True}, "api-encrypt": {"enable": False}, "access-log": {"enable": False}},
        "logging": {"file": {"name": (LAB / "server.log").as_posix()}}}
    (LAB / "application-stage1.yaml").write_text(json.dumps(settings, indent=2), encoding="utf-8")


if __name__ == "__main__":
    LAB.mkdir(exist_ok=True)
    prepare_source()
    prepare_data()
    print("Verified SQL and prepared isolated stage1 files.")
