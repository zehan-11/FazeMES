"""Recompute measured percentiles and render the comparison from sanitized samples, offline."""
import argparse
import csv
import gzip
import html
import json
import math
import re
from datetime import datetime, timedelta, timezone
from pathlib import Path

from benchmark import FIELDS, RESOURCES, summarize
from performance_data import EXPECTED
from prepare import LAB, ROOT
from verify import expect

HERE = Path(__file__).resolve().parent
UI = ROOT / "frontend/src/views/infra/ops/dashboard-benchmark.json"
REPORT = ROOT / "backend/yudao-module-mes/src/main/resources/ops/dashboard-benchmark.json"
USERS = [1, 10, 30, 50]
VARIANTS = ("before", "after")
COLUMNS = ["avg", "p95", "p99", "throughput", "sql", "sqlMs", "cpu", "errorRate", "n"]
ZONE = timezone(timedelta(hours=8))


def date_at(ms):
    return datetime.fromtimestamp(ms / 1000, ZONE).strftime("%Y-%m-%d")


def write_raw(source, folder):
    """Only numeric measurements leave .runtime. Exclude traces, headers, paths and request payloads."""
    summaries = []
    with gzip.open(folder / "requests.csv.gz", "wt", newline="", encoding="ascii") as out, (
            folder / "resources.csv").open("w", encoding="ascii", newline="") as resources:
        calls = csv.writer(out, lineterminator="\n")
        calls.writerow(["variant", "users", *FIELDS])
        host = csv.writer(resources, lineterminator="\n")
        host.writerow(["variant", "users", "at", *RESOURCES])
        for users in USERS:
            for variant in VARIANTS:
                group = source / variant / str(users)
                summary = json.loads((group / "summary.json").read_text())
                expect(summary["users"] == users and summary["variant"] == variant, "Wrong group")
                summaries.append(summary)
                with gzip.open(group / "requests.csv.gz", "rt", encoding="ascii") as raw:
                    for row in csv.DictReader(raw):
                        calls.writerow([variant, users, *(int(row[k]) for k in FIELDS)])
                for row in json.loads((group / "resources.json").read_text()):
                    host.writerow([variant, users, int(row["at"]), *(None if row[k] is None else float(row[k])
                                                                      for k in RESOURCES)])
    (folder / "summary.json").write_text(json.dumps(summaries, indent=2) + "\n", encoding="ascii")


def audit(folder):
    summaries = json.loads((folder / "summary.json").read_text())
    groups = {(r["users"], r["variant"]): r for r in summaries}
    expect(len(groups) == len(summaries) == len(USERS) * 2, "Missing or duplicate run")
    base = groups[(1, "before")]
    expect(len(base["controls"]) == 5 and re.fullmatch("[0-9a-f]{64}", base["fingerprint"]), "Missing controls")
    expect((base["warmup"], base["seconds"], len(base["rounds"])) == (30, 60, 3), "Unexpected timing")
    for r in summaries:
        for k in ("controls", "fingerprint", "warmup", "seconds", "slowMs"):
            expect(r[k] == base[k], "Inconsistent business controls, snapshot or settings: " + k)
        expect(len(r["rounds"]) == 3 and r["end"] - r["start"] == 180000, "Invalid window")
    items = {key: [] for key in groups}
    host = {key: [] for key in groups}
    with gzip.open(folder / "requests.csv.gz", "rt", encoding="ascii") as raw:
        reader = csv.DictReader(raw)
        expect(reader.fieldnames == ["variant", "users", *FIELDS], "Unexpected request field")
        for row in reader:
            key = (int(row["users"]), row["variant"])
            item = {k: int(row[k]) for k in FIELDS}
            expect(item["status"] == 200 and item["code"] == 0 and item["ok"] == 1 and
                   item["shortage"] == len(EXPECTED), "Invalid HTTP or business result")
            expect(item["sqlCount"] > 0 and not item["sqlErrors"], "Invalid SQL measurements")
            expect(groups[key]["start"] <= item["start"] + item["elapsed"] < groups[key]["end"],
                   "Unexpected request outside the window")
            items[key].append(item)
    with (folder / "resources.csv").open(encoding="ascii") as source:
        reader = csv.DictReader(source)
        expect(reader.fieldnames == ["variant", "users", "at", *RESOURCES], "Unexpected resource field")
        for row in reader:
            key = (int(row["users"]), row["variant"])
            at = int(row["at"])
            expect(groups[key]["start"] <= at < groups[key]["end"], "Outside resource window")
            host[key].append({"at": at, **{k: float(row[k]) if row[k] else None for k in RESOURCES}})
    for key, r in groups.items():
        for i, expected in enumerate([*r["rounds"], r["overall"]]):
            seconds = 180 if i == 3 else 60
            left = r["start"] if i == 3 else r["start"] + 60000 * i
            right = left + seconds * 1000
            calls = [v for v in items[key] if left <= v["start"] + v["elapsed"] < right]
            samples = [v for v in host[key] if left <= v["at"] < right]
            actual = summarize(calls, samples, seconds)
            expect(actual == expected, f"Recalculation failed {key} window {i+1}")
            expect(actual["samples"] and actual["cpu"] is not None, "Missing host observations")
    results = []
    for users in USERS:
        before, after = (groups[(users, variant)]["overall"] for variant in VARIANTS)
        # Keep all observations, including slower percentiles. The report shows signed changes.
        expect(before["n"] > 0 and after["n"] > 0, f"Empty group at {users} users")
        results.append({"users": users, "date": date_at(base["start"]), "warmup": 30, "seconds": 60, "rounds": 3,
                        **{variant: {k: group[k] for k in COLUMNS}
                           for variant, group in zip(VARIANTS, (before, after))}})
    print("PASS matched data and 5 business responses. Recomputed 24 windows and 8 aggregates from",
          sum(map(len, items.values())), "requests and", sum(map(len, host.values())), "resource samples.")
    return results, groups, items


def figure(results):
    parts = ['<svg xmlns="http://www.w3.org/2000/svg" width="1100" height="730" viewBox="0 0 1100 730">',
             '<rect width="1100" height="730" rx="20" fill="#f3f7fc"/>',
             '<g font-family="Microsoft YaHei, PingFang SC, sans-serif" fill="#183454">']

    def label(x, y, size, value, extra=""):
        parts.append(f'<text x="{x}" y="{y}" font-size="{size}" {extra}>{html.escape(str(value))}</text>')

    label(36, 50, 26, "FazeMES   生产大屏缺料统计", 'font-weight="700"')
    label(36, 83, 15, f'{results[0]["date"]}   /   每档预热 30 秒，按 3 个 60 秒窗口合并统计')
    for i, (name, color) in enumerate([("优化前", "#98abc6"), ("优化后", "#166ddc")]):
        x = 835 + i * 120
        parts.append(f'<rect x="{x}" y="46" width="24" height="12" rx="4" fill="{color}"/>')
        label(x + 32, 58, 15, name)
    for i, (metric, name) in enumerate([("avg", "平均响应时间（ms）"), ("p95", "P95 响应时间（ms）"),
                                        ("throughput", "吞吐量（次/秒）"), ("sql", "每请求 SQL 执行次数")]):
        x, y = 28 + (i % 2) * 530, 110 + (i // 2) * 286
        parts.append(f'<rect x="{x}" y="{y}" width="514" height="272" rx="14" fill="#fff"/>')
        label(x+22, y+32, 17, name, 'font-weight="600"')
        maximum = max(r[v][metric] for r in results for v in VARIANTS)
        for j, r in enumerate(results):
            top = y + 58 + j * 52
            label(x + 20, top + 17, 14, str(r["users"]) + " 并发")
            for k, variant in enumerate(VARIANTS):
                val = r[variant][metric]
                length = 314 * val / maximum
                color = "#98abc6" if k == 0 else "#166ddc"
                parts.append(f'<rect x="{x+96}" y="{top+17*k}" width="{length:.2f}" height="11" rx="3" fill="{color}"/>')
                label(x + 491, top + 11 + 17*k, 13, f"{val:,.2f}", 'text-anchor="end"')
    label(36, 709, 15, "同一独立数据集  /  25 张开工工单  /  11 张缺料  /  每个图表使用独立的线性刻度")
    return "\n".join(parts + ["</g></svg>\n"])


def report(results, groups, items):
    lines = ["# 生产大屏缺料统计优化实测", "",
             "![请求延迟、吞吐量与数据库执行次数](comparison.svg)", "",
             "## 测试条件", "",
             "在本机独立环境用 JMeter 5.6.3 压测生产大屏 GET 接口，固定查询日期 2026-12-16。每档预热 30 秒，"
             "连续统计三个 60 秒窗口。按客户端完成时间划分请求，窗口外的预热及收尾请求不参与统计。"
             "每个并发档均为持续请求，采用同一个测试账号和本机回环连接。", "",
             "使用同一份运维 JAR，单实例，JVM 初始堆 128 MiB、最大堆 1250 MiB，慢请求阈值 1000 毫秒。"
             "先测原算法，再重启切换为批量计算。测试客户端、MES、MySQL、Redis 和探测器共用主机。"
             "整机 CPU 包含压测工具及其他进程，同一时段请求数不同，因此同时报告吞吐量和 CPU。", "",
             "## 结果", "",
             "每档合并三轮的全部请求计算均值和最近秩 P95、P99。吞吐量等于完成请求数除以 180 秒。"
             "错误率同时检查 HTTP、业务码、追踪 ID 和缺料数。SQL 次数和执行耗时来自对应请求线程的 Druid 统计。", "",
             "| 并发 | 版本 | 请求数 | 均值 ms | P95 ms | P99 ms | 次/秒 | SQL/请求 | 整机 CPU | 错误率 |",
             "|---:|---|---:|---:|---:|---:|---:|---:|---:|---:|"]
    for row in results:
        for key, title in zip(VARIANTS, ("优化前", "优化后")):
            r = row[key]
            lines.append(f'| {row["users"]} | {title} | {r["n"]:,} | {r["avg"]:.2f} | {r["p95"]} | {r["p99"]} | '
                         f'{r["throughput"]:.2f} | {r["sql"]:.2f} | {r["cpu"]:.2f}% | {r["errorRate"]:.2f}% |')
    lines += ["", "以下变化率按（优化后 ÷ 优化前 − 1）计算。正值表示上升，负值表示下降。吞吐量一列为前后比值。", "",
              "| 并发 | 均值变化 | P95 变化 | P99 变化 | 吞吐量倍数 | SQL 次数变化 |",
              "|---:|---:|---:|---:|---:|---:|"]
    for row in results:
        a, b = row["before"], row["after"]
        diff = {k: (b[k] / a[k] - 1) * 100 for k in ["avg", "p95", "p99", "sql"]}
        lines.append(f'| {row["users"]} | {diff["avg"]:+.2f}% | {diff["p95"]:+.2f}% | {diff["p99"]:+.2f}% | '
                     f'{b["throughput"]/a["throughput"]:.2f}× | {diff["sql"]:+.2f}% |')
    lines += ["", "## 连接池与响应波动", "",
              "下表为五秒采样捕捉到的峰值。等待为 0 只说明采样时没有观察到排队。", "",
              "| 并发 | 优化前池占用 | 优化后池占用 | 优化前等待线程 | 优化后等待线程 |", "|---:|---:|---:|---:|---:|"]
    for users in USERS:
        a, b = (groups[(users, v)]["overall"] for v in VARIANTS)
        lines.append(f'| {users} | {a["poolUsage"]:.1f}% | {b["poolUsage"]:.1f}% | {a["waiting"]} | {b["waiting"]} |')
    for row in results:
        users = row["users"]
        a, b = row["before"], row["after"]
        if b["p95"] <= a["p95"]:
            continue
        lines += ["", f'**{users} 并发的 P95 从 {a["p95"]} ms 升到 {b["p95"]} ms。** '
                  "下表保留全部窗口。服务端计时取自同一次请求的访问日志，SQL 列为该窗口的每请求均值。", "",
                  "| 版本 | 窗口 | 请求数 | 客户端 P95 ms | 服务端 P95 ms | SQL 均值 ms |", "|---|---:|---:|---:|---:|---:|"]
        for v, title in zip(VARIANTS, ("优化前", "优化后")):
            run = groups[(users, v)]
            for i, part in enumerate(run["rounds"]):
                server = sorted(r["serverMs"] for r in items[(users, v)]
                                if (r["start"] + r["elapsed"] - run["start"]) // 60000 == i)
                p95 = server[math.ceil(len(server) * .95) - 1]
                lines.append(f'| {title} | {i + 1} | {part["n"]} | {part["p95"]} | {p95} | {part["sqlMs"]:.2f} |')
        lines += ["", "合并后的 P95 来自全部样本排序，各窗口完成请求数不同。当前记录能定位波动时段，"
                  "未采集请求级锁等待与线程调度时间，不能单凭资源曲线确定延迟上升的原因。"]
    lines += ["", "## 业务一致性与适用范围", "",
              "原逻辑为统计一项数量而展开每张工单的物料、库存、预留、跟进和净领用明细。"
              "新逻辑按工单和物料汇总需求、净领用量，分批读取候选库存和有效预留。逐批次扣除预留且不低于零，"
              "再加回本工单实际可用的预留。每张有缺料的工单只计一次。没有缓存业务结果。原齐套详情和出入库流程保持原样。", "",
              "测试包含 25 张开工工单、73 行物料需求，覆盖空物料清单、重复物料、预留、冻结、质检扣留、退料和六位小数边界。"
              "原看板检出预期的 11 张缺料工单，每个正式样本都核对缺料总数。"
              "全厂、车间、工位三种大屏结果仅排除实时字段 updatedAt，另比较工单列表和详情。五组结果的摘要、"
              "测试前后业务表指纹均一致。并发数据反映本机样本，不能据此承诺云端容量。", "",
              "## 复核数据", "",
              "- [请求样本](requests.csv.gz) 包含客户端开始时间戳、客户端及服务端耗时（毫秒）、返回状态、缺料数、SQL 次数、耗时（微秒）和错误数。"
              "按追踪 ID 匹配后只保留数值和分组，无请求内容。",
              "- [资源样本](resources.csv) 以毫秒时间戳对齐主机和 JVM 采样。CPU、内存、堆按有效样本求均值，"
              "GC 增量求和，连接数、池占用及等待取峰值。",
              "- [各轮汇总](summary.json) 包含前后两组的测试时间、指纹、对照结果及 24 个窗口。"
              "从仓库根目录运行 `python -B -X utf8 deploy/ops/performance_report.py` 可离线重算，"
              "重新压测见[运行说明](../README.md)。"]
    return "\n".join(lines) + "\n"


if __name__ == "__main__":
    cli = argparse.ArgumentParser()
    cli.add_argument("--generate", metavar="RUN", help="Create a new report under the local benchmark folder")
    args = cli.parse_args()
    if args.generate:
        expect(re.fullmatch("[A-Za-z0-9_-]{1,32}", args.generate), "Invalid run")
        folder = LAB / "benchmarks" / args.generate / "report"
        folder.mkdir(exist_ok=False)
        write_raw(folder.parent, folder)
    else:
        folder = HERE / "results"
    results, groups, items = audit(folder)
    assets = {"comparison.svg": figure(results), "README.md": report(results, groups, items),
              "dashboard-benchmark.json": json.dumps(results, indent=2) + "\n"}
    for name, content in assets.items():
        if args.generate:
            (folder / name).write_text(content, encoding="utf8", newline="\n")
        else:
            path = UI if name == UI.name else folder / name
            expect(path.read_text(encoding="utf8") == content, f"Stale artifact: {name}")
            if name == UI.name:
                expect(REPORT.read_text(encoding="utf8") == content, "Stale Java report comparison data")
    print("PASS charts, dashboard comparison and report")
