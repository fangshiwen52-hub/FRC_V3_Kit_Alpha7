"""把正確的程式隨機改壞，用標準 javac＋官方外掛當考官，看檢查器會不會漏掉編譯錯誤。

改法：打錯字、換成別的名稱、刪掉一個符號、換成 2026／v2 的舊名稱、數字換型別、刪掉一行匯入。
考官說編譯不過，檢查器就必須報「必改」；考官說編譯會過，檢查器就不能報編譯類的必改。

用法：python maintainer/mutate.py --seed 1 --count 400 [--src 其他專案資料夾 ...] [--lib JAR]
"""
import argparse
import collections
import os
import pathlib
import random
import re
import shutil
import subprocess
import sys
import tempfile
import time

import exam
from jdk import tool

HERE = pathlib.Path(__file__).parent
API = HERE.parent / "project/.frc-v3/lib/wpilib-2027.0.0-alpha-7-api.jar"
OLD = {
    "faceDown": ["a", "southFace", "cross"], "faceUp": ["y"], "faceLeft": ["x"], "faceRight": ["b"], "dpadUp": ["povUp"], "dpadDown": ["povDown"], "dpadLeft": ["povLeft"], "dpadRight": ["povRight"],
    "Mechanism": ["SubsystemBase", "Subsystem"], "Scheduler": ["CommandScheduler"], "runRepeatedly": ["run", "runEnd"], "named": ["withName"], "whenCanceled": ["finallyDo", "whenExited", "onCancel"],
    "getDefault": ["getInstance"], "CommandGamepad": ["CommandXboxController", "XboxController"], "setThrottle": ["set", "setSpeed"], "waitUntil": ["waitFor", "awaitUntil"], "yield": ["yieldNow", "pause"],
    "fork": ["schedule", "start"], "await": ["join", "run"], "awaitAll": ["parallel", "waitAll"], "Seconds": ["Second", "Sec"], "command3": ["command2", "commands3", "command"], "wpilib": ["wpilibj"],
    "OpModeRobot": ["TimedRobot", "CommandRobot"], "ChassisVelocities": ["ChassisSpeeds"], "SwerveModuleVelocity": ["SwerveModuleState"], "Telemetry": ["SmartDashboard"], "RobotState": ["DriverStation"],
}
TOKEN = re.compile(r"//[^\n]*|/\*.*?\*/|\"(?:[^\"\\\n]|\\.)*\"|'(?:[^'\\]|\\.)'|[A-Za-z_]\w*|\d[\w.]*|\s+|.", re.S)


def mutate(r, text):
    toks = TOKEN.findall(text)
    ident = [i for i, t in enumerate(toks) if re.match(r"[A-Za-z_]\w*$", t)]
    code = [i for i, t in enumerate(toks) if not t.isspace() and not t.startswith(("//", "/*"))]
    kind = r.choice(["typo", "swap", "drop", "old", "old", "number", "import"])
    if kind == "old":
        c = [i for i in ident if toks[i] in OLD]
        if c:
            i = r.choice(c)
            toks[i] = r.choice(OLD[toks[i]])
            return "".join(toks), kind
        kind = "typo"
    if kind == "import":
        c = re.findall(r"(?m)^import .*\n", text)
        if c:
            return text.replace(r.choice(c), "", 1), kind
        kind = "drop"
    if kind == "number":
        c = [i for i, t in enumerate(toks) if re.match(r"\d", t)]
        if c:
            toks[r.choice(c)] = r.choice(["\"1\"", "null", "true", "0.5"])
            return "".join(toks), kind
        kind = "swap"
    i = r.choice(ident)
    if kind == "typo":
        t = toks[i]
        k = r.randrange(len(t))
        toks[i] = r.choice([t[:k] + t[k + 1:] or "q", t + "s", t[:k] + t[k].swapcase() + t[k + 1:], t[:k] + r.choice("aeiou") + t[k:]])
    elif kind == "swap":
        toks[i] = toks[r.choice(ident)]
    else:
        toks[r.choice(code)] = ""
    return "".join(toks), kind


def main():
    ap = argparse.ArgumentParser(description="隨機改壞程式，跟標準 javac 對答案")
    ap.add_argument("--seed", type=int, default=int(time.time()))
    ap.add_argument("--count", type=int, default=400)
    ap.add_argument("--src", type=pathlib.Path, action="append", default=[], help="另外拿來改壞的專案（要能單獨編譯）")
    ap.add_argument("--lib", type=pathlib.Path)
    ap.add_argument("--show", type=int, default=0)
    a = ap.parse_args()
    tmp = pathlib.Path(tempfile.mkdtemp())
    try:
        base = []
        for i in range(12):
            g, _ = exam.make(f"{a.seed}/base/{i}", None)
            g.write(tmp / "base" / str(i))
            base.append(tmp / "base" / str(i))
        base += a.src
        kinds = {}
        for n in range(a.count):
            r = random.Random(f"{a.seed}/{n}")
            src = r.choice(a.src) if a.src and r.random() < 0.6 else r.choice(base)
            d = tmp / "m" / f"m{n:05d}"
            shutil.copytree(src / "src", d / "src")
            f = r.choice(sorted(d.rglob("*.java")))
            old = f.read_text(encoding="utf-8")
            new = old
            while new == old:
                new, kinds[d.name] = mutate(r, old)
            f.write_text(new, encoding="utf-8")
        cp = os.pathsep.join([str(API)] + ([str(a.lib)] if a.lib else []))
        exports = ["--add-exports", "jdk.compiler/com.sun.tools.javac.tree=ALL-UNNAMED"]
        subprocess.run([tool("javac"), "-encoding", "UTF-8", "-cp", str(API), "-d", str(tmp / "o"), str(HERE / "oracle/CompileOracle.java")], check=True, stderr=subprocess.DEVNULL)
        out = subprocess.run([tool("java"), *exports, "-cp", os.pathsep.join([str(tmp / "o"), str(API)]), "CompileOracle", str(tmp / "m"), cp], capture_output=True, text=True, encoding="utf-8").stdout
        truth = dict(l.split("\t", 1) for l in out.splitlines() if "\t" in l)
        assert len(truth) == a.count, f"考官只改完 {len(truth)} 題"
        t0 = time.time()
        reports = exam.check(tmp / "m", *(["--lib", str(a.lib)] if a.lib else []))
        spent = time.time() - t0
        fail = ok = hit = 0
        missed, wrong = [], []
        per = collections.defaultdict(lambda: [0, 0])
        for d, t in truth.items():
            levels = exam.by_level(reports[d])
            must = [x for x in levels if x[0] == "必改"]
            if t != "ok":
                fail += 1
                per[kinds[d]][1] += 1
                if must:
                    hit += 1
                    per[kinds[d]][0] += 1
                else:
                    missed.append((d, t))
            else:
                ok += 1
                bad = [x for x in must if x[1] in {"找不到", "參數", "單位", "編譯", "命名", "官方檢查"}]
                if bad:
                    wrong.append((d, bad))
        print("  ".join(f"{k} {g}/{n}" for k, (g, n) in sorted(per.items())))
        print(f"\n種子 {a.seed}：官方編譯不過的 {fail} 題，檢查器報必改 {hit} 題（{hit / max(fail, 1):.1%}）；編譯會過的 {ok} 題，誤報編譯錯誤 {len(wrong)} 題。共 {spent:.1f} 秒")
        for d, t in missed[: a.show]:
            print("漏掉", d, t, "\n", reports[d][-900:])
        for d, b in wrong[: a.show]:
            print("誤報", d, b[:3])
        return not missed and not wrong
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


if __name__ == "__main__":
    sys.exit(not main())
