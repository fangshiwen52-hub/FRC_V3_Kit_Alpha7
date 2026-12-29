"""亂寫程式＋官方排程器當考官。

exam.py 的錯誤是我們自己設計的；這裡反過來：隨機拼出流程程式，不管對錯，直接用官方排程器跑 30 秒模擬時間，
由執行結果決定它有沒有出事（丟例外、整台卡死、後面跑不到、剛啟動就被取代、結束後馬達還在轉），再看檢查器有沒有先提醒。

用法：python maintainer/fuzz.py --seed 1 --count 1000 [--show 5]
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


# 每種事故可以接受的原因（規則名稱）。講錯原因不算抓到。
CAUSES = {
    "丟例外": {"搶機構", "預設指令"},
    "整台卡死": {"迴圈", "卡住"},
    "後面的程式跑不到": {"await", "逾時", "搶機構"},
    "剛啟動就被取代": {"搶機構"},
    "輸出被蓋掉": {"沒占用"},
    "結束後馬達還在轉": {"收尾", "預設指令", "沒占用"},
}


def relevant(proj, f):
    """只算這個流程真的用到的地方；沒用到的方法就算有問題，也不能拿來解釋這次事故。"""
    _, _, path, line, _ = f
    if path.endswith("Flow.java"):
        return True
    k = re.search(r"M(\d)\.java$", path).group(1)
    flow = next(proj.rglob("Flow.java")).read_text(encoding="utf-8")
    text = (proj / path).read_text(encoding="utf-8").split("\n")[line - 1]
    m = re.search(r"(?:Command|void|boolean) (\w+)\(", text)
    name = {"waitHere": "until", "nap": "until"}.get(m.group(1), m.group(1)) if m else ""  # 這兩個輔助方法只給 until 用
    return f"m{k}.{name}(" in flow if name else f"m{k}." in flow


def mechanism(r, pid, k):
    """隨機機構：每個地方都有一定機率寫錯。"""
    def ok(p):
        return r.random() < p
    co = "co"
    default = "setDefaultCommand(halt());" if ok(0.9) else r.choice(["", "setDefaultCommand(idle());"])
    clean = ".whenCanceled(this::off)" if ok(0.85) else ""
    wait = r.choices([
        "while (!isReady()) { co.yield(); }",
        "do { co.yield(); } while (!isReady());",
        "co.waitUntil(this::isReady, Seconds.of(2));",
        "while (!isReady()) { motor.setVoltage(4); co.wait(Seconds.of(0.04)); }",
        "for (int i = 0; i < 100 && !isReady(); i++) co.yield();",
        "do { motor.setVoltage(4); } while (!isReady());",
        "for (; !isReady(); ) { motor.setVoltage(4); }",
        "waitHere();",
        "while (true) { if (isReady()) { break; } co.yield(); }",
        "while (true) { if (isReady()) { co.yield(); break; } motor.setVoltage(4); }",
        "nap(co);",
    ], [6, 4, 6, 3, 3, 1, 1, 1, 4, 1, 3])[0]
    helper = ""
    if "waitHere" in wait:
        helper = "private void waitHere() { while (!isReady()) {} }"
    if "nap(" in wait:
        helper = r.choice(["private void nap(Coroutine k) { while (!isReady()) { k.yield(); } }", "private void nap(Coroutine k) { k.wait(Seconds.of(0.5)); }"])
    end = "off();" if ok(0.8) else ""
    bail = r.choice(["", "", "if (co.waitUntil(this::isReady, Seconds.of(0.1)).timedOut()) { return; }", "if (co.waitUntil(this::isReady, Seconds.of(0.1)).timedOut()) { off(); return; }"])
    return f"""package fuzz.{pid};
import static org.wpilib.units.Units.*;
import fuzz.rt.*;
import org.wpilib.command3.*;

public class M{k} implements Mechanism {{
  public final Motor motor = new Motor();
  public M{k}() {{ {default} }}
  @Override public Scheduler getRegisteredScheduler() {{ return Env.s; }}
  private void off() {{ motor.stop(); }}
  public boolean isReady() {{ return motor.ready(); }}
  public Command halt() {{ return runRepeatedly(this::off).withPriority(Command.LOWEST_PRIORITY).named("halt"); }}
  public Command spin() {{ return runRepeatedly(() -> motor.setVoltage(6)){clean}.named("spin{k}"); }}
  public Command timed() {{ return run(co -> {{ motor.setVoltage(5); co.wait(Seconds.of(0.4)); {end} }}).whenCanceled(this::off).named("timed{k}"); }}
  public Command until() {{ return run(co -> {{ motor.setVoltage(4); {wait} off(); }}).whenCanceled(this::off).named("until{k}"); }}
  public Command bail() {{ return run(co -> {{ motor.setVoltage(4); {bail} co.wait(Seconds.of(0.2)); off(); }}).whenCanceled(this::off).named("bail{k}"); }}
  public Command waitReady() {{ return run(co -> {{ while (!isReady()) {{ co.yield(); }} }}).named("waitReady{k}"); }}
  public void push(double v) {{ motor.want = v; motor.setVoltage(v); }}
  {helper}
}}
"""


class Flow:
    def __init__(self, r):
        self.r = r
        self.n = 0
        self.vars = 0
        self.helpers = []

    def one(self, k=None):
        """一個命令運算式。"""
        r = self.r
        k = r.randrange(3) if k is None else k
        c = r.choices([f"m{k}.spin()", f"m{k}.timed()", f"m{k}.until()", f"m{k}.bail()", f"m{k}.waitReady()", f"m{k}.spin().withTimeout(Seconds.of(0.5))", "group"], [4, 5, 4, 3, 2, 4, 2])[0]
        if c != "group":
            return c
        a, b = self.one(), self.one()
        return r.choice([f"Command.sequence({a}, {b}).named(\"g\")", f"Command.parallel({a}, {b}).named(\"g\")", f"Command.race({a}, {b}).named(\"g\")", f"{a}.andThen({b}).named(\"g\")"])

    def hold(self, e, out):
        """有時候先存成變數或包成方法。"""
        x = self.r.random()
        if x < 0.25:
            self.vars += 1
            out.append(f"var v{self.vars} = {e};")
            return f"v{self.vars}"
        if x < 0.4:
            self.vars += 1
            self.helpers.append(f"static Command h{self.vars}(M0 m0, M1 m1, M2 m2) {{ return {e}; }}")
            return f"h{self.vars}(m0, m1, m2)"
        return e

    def step(self, depth=0):
        r = self.r
        k = r.randrange(3)
        out = []
        kind = r.choices(["await", "fork", "all", "any", "wait", "until", "until0", "if", "loop", "spinloop", "push", "return"], [7, 5, 3, 2, 4, 5, 1, 2 if depth < 2 else 0, 2 if depth < 2 else 0, 1, 1, 1])[0]
        if kind == "await":
            e = self.hold(self.one(), out)
            out.append(f"co.await({e});")
        elif kind == "fork":
            e = self.hold(self.one(), out)
            out.append(f"co.fork({e});")
        elif kind in ("all", "any"):
            a, b = self.hold(self.one(), out), self.hold(self.one(), out)
            out.append(f"co.await{'All' if kind == 'all' else 'Any'}({a}, {b});")
        elif kind == "wait":
            out.append(f"co.wait(Seconds.of({r.choice([0.1, 0.3, 0.6])}));")
        elif kind == "until":
            out.append(f"co.waitUntil(m{k}::isReady, Seconds.of(1));")
        elif kind == "until0":
            out.append(f"co.waitUntil(m{k}::isReady);")
        elif kind == "if":
            c = r.choice([f"m{k}.isReady()", f"!m{k}.isReady()"])
            s = f"if ({c}) {{ {' '.join(self.step(depth + 1))} }}"
            if r.random() < 0.5:
                s += f" else {{ {' '.join(self.step(depth + 1))} }}"
            out.append(s)
        elif kind == "loop":
            self.vars += 1
            me = self.vars
            body = " ".join(self.step(depth + 1))
            out.append(r.choice([f"for (int i{me} = 0; i{me} < 3; i{me}++) {{ {body} }}", f"int n{me} = 0; do {{ {body} co.yield(); }} while (++n{me} < 3);"]))
        elif kind == "spinloop":
            out.append(r.choice([f"while (!m{k}.isReady()) {{ co.yield(); }}", f"for (int i = 0; i < 50 && !m{k}.isReady(); i++) {{ co.yield(); }}", f"do {{ m{k}.push(3); }} while (!m{k}.isReady());"]))
        elif kind == "push":
            out.append(f"m{k}.push(4); co.wait(Seconds.of(0.3)); m{k}.push(0);")
        else:
            out.append(f"if (m{k}.isReady()) {{ Env.leave(); return; }}")
        return out

    def source(self, pid):
        body = []
        n = self.r.randint(2, 6)
        for i in range(1, n + 1):
            body.append(f"Env.mark({i});")
            body += self.step()
        lines = "\n      ".join(body)
        return f"""package fuzz.{pid};
import static org.wpilib.units.Units.*;
import fuzz.rt.*;
import org.wpilib.command3.*;

public final class Flow {{
  public static final int STEPS = {n};
  private Flow() {{}}
  public static Command main(M0 m0, M1 m1, M2 m2) {{
    return Command.noRequirements(co -> {{
      {lines}
    }}).named("flow");
  }}
  {chr(10).join('  ' + h for h in self.helpers)}
}}
"""


def main():
    ap = argparse.ArgumentParser(description="隨機程式＋官方排程器當考官")
    ap.add_argument("--seed", type=int, default=int(time.time()))
    ap.add_argument("--count", type=int, default=600)
    ap.add_argument("--show", type=int, default=0, help="印出前幾題漏掉的程式")
    ap.add_argument("--extra", type=int, default=0, help="印出前幾題多報的程式")
    a = ap.parse_args()
    tmp = pathlib.Path(tempfile.mkdtemp())
    try:
        proj, cls = tmp / "p", tmp / "cls"
        cls.mkdir()
        files = []
        for i in range(a.count):
            pid = f"p{i:05d}"
            r = random.Random(f"{a.seed}/{i}")
            d = proj / pid / "src/main/java/fuzz" / pid
            d.mkdir(parents=True)
            for k in range(3):
                (d / f"M{k}.java").write_text(mechanism(r, pid, k), encoding="utf-8")
            (d / "Flow.java").write_text(Flow(r).source(pid), encoding="utf-8")
            files += [str(d / f"{n}.java") for n in ("M0", "M1", "M2", "Flow")]
        support = [str(p) for p in (HERE / "oracle").glob("*.java")] + [str(HERE / "behavior/alpha7/org/wpilib/command3/FakeRobot.java")]
        (tmp / "args").write_text("\n".join(f'"{f}"'.replace("\\", "/") for f in files + support), encoding="utf-8")
        c = subprocess.run([tool("javac"), "-nowarn", "-encoding", "UTF-8", "-cp", str(API), "-d", str(cls), f"@{tmp / 'args'}"], capture_output=True, text=True, encoding="utf-8")
        assert c.returncode == 0, c.stderr[:3000]
        # 考官：官方排程器
        out = subprocess.run([tool("java"), "--add-opens", "java.base/jdk.internal.vm=ALL-UNNAMED", "--add-opens", "java.base/java.lang=ALL-UNNAMED",
                              "-Dstdout.encoding=UTF-8", "-cp", os.pathsep.join([str(cls), str(API)]), "org.wpilib.command3.Oracle", "0", str(a.count)],
                             capture_output=True, text=True, encoding="utf-8").stdout
        truth = dict(l.split("\t") for l in out.splitlines() if re.match(r"p\d{5}\t", l))
        assert len(truth) == a.count, out[-3000:]
        # 考生：檢查器
        rt = tmp / "rt"
        rt.mkdir()
        shutil.copytree(cls / "fuzz/rt", rt / "fuzz/rt")
        lib = tmp / "rt.jar"
        subprocess.run([tool("jar"), "cf", str(lib), "-C", str(rt), "."], check=True, stderr=subprocess.DEVNULL)
        t0 = time.time()
        reports = exam.check(proj, "--lib", str(lib))
        spent = time.time() - t0
        kinds = collections.defaultdict(lambda: [0, 0])
        missed, extra, good, bad = [], [], 0, 0
        for pid, t in truth.items():
            fs = [f for f in exam.by_level(reports[pid]) if relevant(proj / pid, f)]
            if t == "ok":
                good += 1
                if any(f[0] != "提醒" for f in fs):
                    extra.append((pid, fs))
                continue
            bad += 1
            found = {f[1] for f in fs}
            every = True
            for k in t.split(";"):
                hit = bool(found & CAUSES[k])
                kinds[k][1] += 1
                kinds[k][0] += hit
                every &= hit
            if not every:
                missed.append((pid, t))
        for k, (g, n) in sorted(kinds.items()):
            print(f"{g}/{n}  {k}")
        print(f"\n種子 {a.seed}：官方排程器跑出事故的 {bad} 題，每個事故都有事先講到原因的 {bad - len(missed)} 題（{(bad - len(missed)) / max(bad, 1):.1%}）；")
        print(f"這次跑起來沒事的 {good} 題，其中 {len(extra)} 題有「必改」或「請確認」。檢查 {a.count} 題共 {spent:.1f} 秒")
        c = collections.Counter(k for _, fs in extra for k in {f[:2] for f in fs if f[0] != "提醒"})
        print("沒出事但有意見的：", {"".join(k): n for k, n in c.most_common()})
        for pid, t in missed[: a.show]:
            print("\n##### 漏掉", pid, t)
            for f in sorted((proj / pid).rglob("*.java")):
                print("--", f.name, "\n" + f.read_text(encoding="utf-8"))
        for pid, fs in extra[: a.extra]:
            print("\n##### 多報", pid, [(f[1], f[2][-10:], f[3], f[4][:60]) for f in fs if f[0] != "提醒"])
            for f in sorted((proj / pid).rglob("*.java")):
                print("--", f.name, "\n" + f.read_text(encoding="utf-8"))
        return not missed
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


if __name__ == "__main__":
    sys.exit(not main())
