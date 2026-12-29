"""隨機出題機：每一題都是一個小專案，名稱、結構、寫法隨機，再隨機放進一個錯誤。

檔案用途：固定題庫（cases.py）的答案是事先知道的，規則可能只是剛好會做那幾題。這裡每次用不同的亂數種子出新題，
量出「有錯的抓到幾題」和「沒錯的誤報幾題」。

用法：
  python maintainer/exam.py                     # 用目前時間當種子，出 40 組正確專案＋每種錯誤各 6 題
  python maintainer/exam.py --seed 123 --per 20 # 指定種子與題數（同一個種子一定出同一份考卷）
  python maintainer/exam.py --keep 資料夾        # 把考卷留下來看

開發規則：調整檢查器時只能看開發種子（小於 100000）的題目；驗收用沒看過的種子，漏掉的題目要如實記錄。
"""
import argparse
import pathlib
import random
import re
import shutil
import subprocess
import sys
import tempfile
import time

from jdk import tool

HERE = pathlib.Path(__file__).parent
KIT = HERE.parent / "project/.frc-v3"
JAR = KIT / "v3check.jar"
MECHS = ["Intake", "Shooter", "Climber", "Hopper", "Turret", "Kicker", "Conveyor", "Gripper", "Feeder", "Indexer", "Launcher", "Winch", "Spindexer", "Lift", "Claw"]
BUTTONS = ["faceDown", "faceUp", "faceLeft", "faceRight", "leftBumper", "rightBumper", "dpadUp", "dpadDown", "dpadLeft", "dpadRight", "leftTrigger", "rightTrigger"]


class Gen:
    """一個隨機專案。"""

    def __init__(self, seed):
        self.r = r = random.Random(seed)
        self.root = r.choice(["first.robot", "frc.robot"])
        self.co = r.choice(["co", "coroutine", "c", "routine", "self"])
        self.pkg = r.choice(["mechanisms", "subsystems", "parts"])
        names = r.sample(MECHS, 3)
        self.m = [self.mech(n) for n in names]
        self.button = r.sample(BUTTONS, 6)
        self.rio = f"{self.r.choice(['Score', 'Cycle', 'Combo', 'Super'])}{self.r.choice(['Routines', 'Flows', 'Actions'])}"
        self.extra_routine = []
        self.extra_bind = []
        self.extra_opmode = []
        self.robot_body = "Scheduler.getDefault().run();"
        self.auto_start = True
        self.files = {}

    # ---- 隨機的小寫法
    def var(self):
        return self.r.choice(["a", "tmp", "value", "x1", "out", "item", "next"]) + str(self.r.randint(1, 99))

    def num(self, lo=1, hi=11):
        return round(self.r.uniform(lo, hi), self.r.choice([0, 1, 2])) or 1.0

    def sec(self, lo=0.2, hi=2.5):
        v = round(self.r.uniform(lo, hi), 2)
        return self.r.choice([f"Seconds.of({v})", f"Milliseconds.of({int(v * 1000)})"])

    def lam(self, stmts):
        """協程 lambda。"""
        return f"{self.r.choice([self.co, '(' + self.co + ')'])} -> {{ {' '.join(stmts)} }}"

    def mech(self, name):
        r = self.r
        return {
            "name": name, "motor": r.choice(["motor", "m_motor", "leader", "drive"]), "sensor": r.choice(["ready", "beamBreak", "atGoal", "loaded"]),
            "off": r.choice(["off", "stopMotor", "cut", "halt"]), "stop": r.choice(["stop", "rest", "idleStop"]), "spin": r.choice(["spin", "runAt", "roll", "feed"]),
            "timed": r.choice(["spinFor", "pulse", "runFor", "burst"]), "until": r.choice(["loadUntil", "runUntilReady", "collect"]), "ask": r.choice(["isReady", "hasPiece", "atSpeed"]),
            "ch": None, "default": None, "extra": [], "supers": "", "field": name[0].lower() + name[1:],
        }

    # ---- 機構
    def mech_src(self, m, i):
        r, co = self.r, self.co
        volts = r.random() < 0.5
        put = (lambda v: f"{m['motor']}.setVoltage({v});") if volts else (lambda v: f"{m['motor']}.setThrottle({v});")
        self_ = r.choice(["", "this."])
        off_body = r.choice([put("0"), put("0.0"), f"{m['motor']}.setThrottle(0);"])
        off_ref = r.choice([f"this::{m['off']}", f"() -> {m['off']}()", f"() -> {{ {m['off']}(); }}"])
        default = m["default"] if m["default"] is not None else f"{self_}setDefaultCommand({self_}{m['stop']}());"
        wait_loop = r.choice([
            f"while (!{m['ask']}()) {{ {co}.yield(); }}",
            f"do {{ {co}.yield(); }} while (!{m['ask']}());",
            f"{co}.waitUntil(this::{m['ask']}, {self.sec(1, 3)});",
            f"for (int i = 0; i < {r.randint(20, 90)} && !{m['ask']}(); i++) {{ {co}.yield(); }}",
        ])
        ch = m["ch"] if m["ch"] is not None else i
        m["ch"] = ch
        return f"""package {self.root}.{self.pkg};

import static org.wpilib.units.Units.*;

import java.util.function.*;
import org.wpilib.command3.*;
import org.wpilib.command3.button.*;
import org.wpilib.drivers.motor.PWMSparkMax;
import org.wpilib.units.measure.Time;

public class {m['name']} {m['supers']}implements Mechanism {{
  final PWMSparkMax {m['motor']};
  private final BooleanSupplier {m['sensor']};

  public {m['name']}(int channel, BooleanSupplier {m['sensor']}) {{
    {m['motor']} = new PWMSparkMax(channel);
    this.{m['sensor']} = {m['sensor']};
    {default}
  }}

  public Command {m['stop']}() {{
    return {self_}runRepeatedly({off_ref}).withPriority(Command.LOWEST_PRIORITY).named("{m['name']}.Stop");
  }}

  public Command {m['spin']}(double amount) {{
    return runRepeatedly(() -> {put('amount')[:-1]}).whenCanceled({off_ref}).named("{m['name']}.Spin");
  }}

  public Command {m['timed']}(double amount, Time time) {{
    return {self_}run({co} -> {{
          {put('amount')}
          {co}.wait(time);
          {m['off']}();
        }}).whenCanceled({off_ref}).named("{m['name']}.Timed");
  }}

  public Command {m['until']}(double amount) {{
    return run({co} -> {{
          {put('amount')}
          {wait_loop}
          {m['off']}();
        }}).whenCanceled({off_ref}).named("{m['name']}.Until");
  }}

  public boolean {m['ask']}() {{
    return {m['sensor']}.getAsBoolean();
  }}

  private void {m['off']}() {{
    {off_body}
  }}
{chr(10).join('  ' + x for x in m['extra'])}
}}
"""

    # ---- 流程
    def finite(self, m, var=None):
        v = var or m["field"]
        return self.r.choice([f"{v}.{m['timed']}({self.num()}, {self.sec()})", f"{v}.{m['until']}({self.num()})", f"{v}.{m['spin']}({self.num()}).withTimeout({self.sec()})"])

    def endless(self, m, var=None):
        return f"{var or m['field']}.{m['spin']}({self.num()})"

    def steps(self):
        r, co = self.r, self.co
        a, b, c = r.sample(self.m, 3)
        out = []
        for _ in range(r.randint(2, 4)):
            k = r.randint(0, 6)
            if k == 0:
                out.append(f"{co}.await({self.finite(a)});")
            elif k == 1:
                out.append(f"{co}.fork({self.endless(a)}); {co}.waitUntil({b['field']}::{b['ask']}, {self.sec(1, 3)}); {co}.await({self.finite(b)});")
            elif k == 2:
                out.append(f"{co}.awaitAll({self.finite(a)}, {self.finite(b)});")
            elif k == 3:
                out.append(f"if ({c['field']}.{c['ask']}()) {{ {co}.await({self.finite(c)}); }} else {{ {co}.wait({self.sec()}); }}")
            elif k == 4:
                v = self.var()
                out.append(f"var {v} = {self.finite(b)}; {co}.await({v});")
            elif k == 5:
                out.append(f"for (int n = 0; n < {r.randint(2, 4)}; n++) {{ {co}.await({self.finite(a)}); }}")
            else:
                out.append(f"{co}.awaitAny({self.finite(b)}, {self.finite(c)});")
        return out

    def params(self):
        return ", ".join(f"{m['name']} {m['field']}" for m in self.m)

    def args(self, base="robot."):
        return ", ".join(base + m["field"] for m in self.m)

    def routine_src(self):
        body = "\n        ".join(self.steps())
        return f"""package {self.root}.routines;

import static org.wpilib.units.Units.*;

import {self.root}.{self.pkg}.*;
import java.util.List;
import org.wpilib.command3.*;
import org.wpilib.command3.button.*;

public final class {self.rio} {{
  private {self.rio}() {{}}

  public static Command main({self.params()}) {{
    return Command.noRequirements({self.co} -> {{
        {body}
      }}).named("Main");
  }}
{chr(10).join('  ' + x for x in self.extra_routine)}
}}
"""

    def build(self):
        self.r.shuffle(self.m)
        base = self.r.randint(0, 5)
        for i, m in enumerate(self.m):
            self.files[f"{self.pkg}/{m['name']}.java"] = self.mech_src(m, base + i)
        self.files[f"routines/{self.rio}.java"] = self.routine_src()
        fields = "\n".join(f"  public final {m['name']} {m['field']} = new {m['name']}({m['ch']}, () -> false);" for m in self.m)
        self.files["Robot.java"] = f"""package {self.root};

import static org.wpilib.units.Units.*;

import {self.root}.{self.pkg}.*;
import org.wpilib.command3.*;
import org.wpilib.command3.button.CommandGamepad;
import org.wpilib.framework.OpModeRobot;

public class Robot extends OpModeRobot {{
  public final CommandGamepad driver = new CommandGamepad(0);
{fields}

  @Override
  public void robotPeriodic() {{
    {self.robot_body}
  }}
}}
"""
        a, b, c = self.m
        self.files["opmodes/Drive.java"] = f"""package {self.root}.opmodes;

import static org.wpilib.units.Units.*;

import {self.root}.*;
import {self.root}.routines.*;
import java.util.function.*;
import org.wpilib.command3.*;
import org.wpilib.command3.button.*;
import org.wpilib.opmode.*;

@Teleop(name = "Drive")
public class Drive extends CommandOpMode {{
  public Drive(Robot robot) {{
    on(robot.driver.{self.button[0]}()).whileTrue(robot.{self.endless(a)});
    on(robot.driver.{self.button[1]}()).onTrue(robot.{self.finite(b)});
    on(robot.driver.{self.button[2]}()).onTrue({self.rio}.main({self.args()}));
{chr(10).join('    ' + x for x in self.extra_bind)}
  }}
{chr(10).join('  ' + x for x in self.extra_opmode)}
}}
"""
        self.files["opmodes/Auto.java"] = f"""package {self.root}.opmodes;

import {self.root}.*;
import {self.root}.routines.*;
import org.wpilib.command3.*;
import org.wpilib.opmode.*;

@Autonomous(name = "Auto")
public class Auto extends CommandOpMode {{
  private final Command routine;

  public Auto(Robot robot) {{
    routine = {self.rio}.main({self.args()});{'' if self.auto_start else chr(10) + '    Scheduler.getDefault().schedule(routine); /*BUG*/'}
  }}

  @Override
  public void start() {{
    {'Scheduler.getDefault().schedule(routine);' if self.auto_start else ''}
  }}

  @Override
  public void end() {{
    Scheduler.getDefault().cancel(routine);
  }}
}}
"""
        base_op = (KIT / "templates/first/robot/opmodes/CommandOpMode.java").read_text(encoding="utf-8")
        self.files["opmodes/CommandOpMode.java"] = base_op.replace("package first.robot.opmodes;", f"package {self.root}.opmodes;")

    def write(self, where):
        src = where / "src/main/java" / self.root.replace(".", "/")
        for name, text in self.files.items():
            p = src / name
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(text, encoding="utf-8")


# ---------------------------------------------------------------- 錯誤種類
# 每個函式把一個錯誤放進專案（用 /*BUG*/ 標記那一行），回傳可以接受的規則名稱。
BUGS = {}


def bug(name):
    def add(f):
        BUGS[name] = f
        return f
    return add


def host(g, code):
    """把一段錯誤的命令放進隨機一個機構。{co}、{ask}、{off}、{on} 會換成那個機構的名稱。"""
    m = g.r.choice(g.m)
    on = f"{m['motor']}.setThrottle({g.r.choice(['0.4', '1', '0.75'])});"
    m["extra"].append(code.replace("<co>", g.co).replace("<ask>", m["ask"] + "()").replace("<off>", m["off"] + "()").replace("<on>", on).replace("<sensor>", m["sensor"]))
    return m


def two(g):
    return g.r.sample(g.m, 2)


def flow(g, stmts, name="extra"):
    g.extra_routine.append(f"public static Command {name}({g.params()}) {{ return Command.noRequirements({g.lam(stmts)}).named(\"{name}\"); }}")


@bug("迴圈沒有讓出")
def _(g):
    loop = g.r.choice(["while (!<ask>) { <on> } /*BUG*/", "do { <on> } while (!<ask>); /*BUG*/", "for (;;) { if (<ask>) { break; } <on> } /*BUG*/",
                       "for (int i = 0; !<ask>; i++) { <on> } /*BUG*/", "boolean done = false; while (!done) { done = <ask>; } /*BUG*/"])
    host(g, f"public Command extra() {{ return run(<co> -> {{ {loop} <off>; }}).whenCanceled(this::OFF).named(\"extra\"); }}")
    return {"迴圈"}


@bug("只有部分路徑讓出")
def _(g):
    loop = g.r.choice(["while (true) { if (<ask>) { <co>.yield(); } else { <on> } } /*BUG*/", "while (!<ask>) { if (<sensor>.getAsBoolean()) { continue; } <co>.yield(); } /*BUG*/",
                       "do { switch (getName().length()) { case 1 -> <co>.yield(); case 2 -> <co>.wait(Seconds.of(0.1)); default -> { <on> } } } while (!<ask>); /*BUG*/",
                       "while (true) { try { <co>.yield(); } catch (RuntimeException e) { continue; } if (<ask>) { break; } } while (true) { if (!<ask>) { <on> } else { <co>.yield(); } } /*BUG*/"])
    host(g, f"public Command extra() {{ return run(<co> -> {{ {loop} }}).whenCanceled(this::OFF).named(\"extra\"); }}")
    return {"迴圈"}


@bug("協程交給不會讓出的方法")
def _(g):
    host(g, "private void helper(Coroutine k) { if (<ask>) { k.yield(); } } public Command extra() { return run(<co> -> { while (!<ask>) { helper(<co>); } <off>; }).whenCanceled(this::OFF).named(\"extra\"); } /*BUG*/")
    return {"迴圈"}


@bug("在原地忙等")
def _(g):
    wait = g.r.choice(["while (!<ask>) {}", "while (!<ask>) { <on> }", "while (!<sensor>.getAsBoolean()) { Thread.onSpinWait(); }", "do { <on> } while (!<ask>);",
                       "for (int i = 0; !<ask>; i++) {}", "double end = org.wpilib.system.Timer.getTimestamp() + 1; while (org.wpilib.system.Timer.getTimestamp() < end) {}",
                       "boolean ok; do { ok = <ask>; } while (!ok);"])
    if g.r.random() < 0.5:
        host(g, f"private void waitHere() {{ {wait} }} /*BUG*/ public Command extra() {{ return run(<co> -> {{ waitHere(); <off>; }}).whenCanceled(this::OFF).named(\"extra\"); }}")
    else:
        host(g, f"public Command extra() {{ return runRepeatedly(() -> {{ {wait} }}).whenCanceled(this::OFF).named(\"extra\"); }} /*BUG*/")
    return {"卡住"}


@bug("用 sleep 或 delay")
def _(g):
    s = g.r.choice(["try { Thread.sleep(400); } catch (InterruptedException e) {}", "org.wpilib.system.Timer.delay(0.4);", "try { java.util.concurrent.TimeUnit.MILLISECONDS.sleep(400); } catch (InterruptedException e) {}"])
    host(g, f"public Command extra() {{ return run(<co> -> {{ <on> {s} <off>; }}).whenCanceled(this::OFF).named(\"extra\"); }} /*BUG*/")
    return {"卡住"}


@bug("await 永遠不會結束的命令")
def _(g):
    a, b = two(g)
    e = g.endless(a)
    k = g.r.randint(0, 4)
    if k == 0:
        s = [f"{g.co}.await({e}); /*BUG*/", f"{g.co}.await({g.finite(b)});"]
    elif k == 1:
        v = g.var()
        s = [f"var {v} = {e}; {g.co}.await({v}); /*BUG*/", f"{g.co}.await({g.finite(b)});"]
    elif k == 2:
        s = [f"{g.co}.awaitAll({e}, {g.finite(b)}); /*BUG*/", "System.out.println(1);"]
    elif k == 3:
        g.extra_routine.append(f"private static Command wrap({a['name']} z) {{ return z.{a['spin']}(3); }}")
        s = [f"{g.co}.await(wrap({a['field']})); /*BUG*/", f"{g.co}.wait({g.sec()});"]
    else:
        s = [f"if ({b['field']}.{b['ask']}()) {{ {g.co}.await({e}); }} /*BUG*/", f"{g.co}.await({g.finite(b)});"]
    flow(g, s)
    return {"await"}


@bug("永不結束的命令後面接 andThen／sequence")
def _(g):
    a, b = two(g)
    code = g.r.choice([f"{g.endless(a)}.andThen({g.finite(b)})", f"Command.sequence({g.endless(a)}, {g.finite(b)})", f"Command.sequence({g.finite(b)}, {g.endless(a)}, {g.finite(b)})"])
    g.extra_routine.append(f"public static Command extra({g.params()}) {{ return {code}.named(\"extra\"); }} /*BUG*/")
    return {"await"}


@bug("fork 後立刻被同機構的命令取代")
def _(g):
    a, b = two(g)
    a["extra"].append(f"public Command waitReady() {{ return run({g.co} -> {{ while (!{a['ask']}()) {{ {g.co}.yield(); }} }}).named(\"wait\"); }}")
    k = g.r.randint(0, 3)
    after = g.r.choice([f"{a['field']}.waitReady()", g.finite(a)])
    if k == 0:
        s = [f"{g.co}.fork({g.endless(a)}); {g.co}.await({after}); /*BUG*/"]
    elif k == 1:
        x, y = g.var(), g.var() + "b"
        s = [f"var {x} = {g.endless(a)}; var {y} = {after}; {g.co}.fork({x}); {g.co}.await({y}); /*BUG*/"]
    elif k == 2:
        s = [f"{g.co}.fork({g.endless(a)}); {g.co}.waitUntil({b['field']}::{b['ask']}, {g.sec()}); {g.co}.await({a['field']}.waitReady()); /*BUG*/"]
    else:
        s = [f"{g.co}.fork({g.endless(a)}); {g.co}.fork({g.endless(a)}); /*BUG*/", f"{g.co}.park();"]
    flow(g, s + ([f"{g.co}.await({g.finite(b)});"] if k != 3 else []))
    return {"搶機構"}


@bug("同時執行兩個同機構命令")
def _(g):
    a, b = two(g)
    x, y = g.finite(a), g.r.choice([g.finite(a), g.endless(a)])
    k = g.r.randint(0, 5)
    if k == 0:
        flow(g, [f"{g.co}.awaitAll({x}, {g.finite(b)}, {y}); /*BUG*/"])
    elif k == 1:
        flow(g, [f"{g.co}.awaitAny({x}, {y}); /*BUG*/"])
    elif k == 2:
        v = g.var()
        flow(g, [f"var {v} = {y}; {g.co}.awaitAll(List.of({x}, {v})); /*BUG*/"])
    elif k == 3:
        g.extra_routine.append(f"public static Command extra({g.params()}) {{ return Command.parallel({x}, {y}).named(\"extra\"); }} /*BUG*/")
    elif k == 4:
        g.extra_routine.append(f"public static Command extra({g.params()}) {{ return {x}.alongWith({y}).named(\"extra\"); }} /*BUG*/")
    else:
        v = g.var()
        flow(g, [f"{a['name']} {v} = {a['field']}; {g.co}.awaitAll({x}, {g.finite(a, v)}); /*BUG*/"])
    return {"搶機構"}


@bug("沒有占用就直接操作機構")
def _(g):
    m = g.r.choice(g.m)
    m["extra"].append(f"public void push(double v) {{ {m['motor']}.setThrottle(v); }}")
    k = g.r.randint(0, 2)
    if k == 0:
        flow(g, [f"{m['field']}.push(0.5); /*BUG*/", f"{g.co}.wait({g.sec()});", f"{m['field']}.push(0);"])
    elif k == 1:
        m["extra"].append(f"public Command extra() {{ return Command.noRequirements({g.co} -> {{ push(0.5); {g.co}.wait({g.sec()}); {m['off']}(); }}).whenCanceled(this::{m['off']}).named(\"extra\"); }} /*BUG*/")
    else:
        a, b = two(g)
        b["extra"].append(f"public void shove() {{ {b['motor']}.setThrottle(0.6); }}")
        g.extra_routine.append(f"public static Command extra({g.params()}) {{ return {a['field']}.runRepeatedly(() -> {b['field']}.shove()).named(\"extra\"); }} /*BUG*/")
    return {"沒占用"}


@bug("搖桿只讀一次")
def _(g):
    m = g.r.choice(g.m)
    axis = g.r.choice(["getLeftY", "getRightY", "getLeftX", "getRightTrigger"])
    k = g.r.randint(0, 3)
    call = f"robot.driver.{axis}()"
    if k == 0:
        g.extra_bind.append(f"setDefaultCommand(robot.{m['field']}, robot.{m['field']}.{m['spin']}(-{call})); /*BUG*/")
    elif k == 1:
        v = g.var()
        g.extra_bind.append(f"double {v} = {call} * 6; on(robot.driver.{g.button[3]}()).whileTrue(robot.{m['field']}.{m['spin']}({v})); /*BUG*/")
    elif k == 2:
        m["extra"].append(f"public Command extra(CommandGamepad pad) {{ double v = -pad.{axis}(); return runRepeatedly(() -> {m['motor']}.setThrottle(v)).whenCanceled(this::{m['off']}).named(\"extra\"); }} /*BUG*/")
    else:
        flow(g, [f"{g.co}.await({m['field']}.{m['spin']}(new CommandGamepad(1).{axis}())); /*BUG*/"])
    return {"搖桿"}


@bug("馬達腳位重複")
def _(g):
    a, b = two(g)
    a["ch"] = 7
    b["ch"] = 7
    return {"重複編號"}


@bug("沒有會停的預設指令")
def _(g):
    m = g.r.choice(g.m)
    m["default"] = g.r.choice(["", "setDefaultCommand(idle());"])
    return {"預設指令"}


@bug("預設指令沒有占用自己")
def _(g):
    a, b = two(g)
    if g.r.random() < 0.5:
        a["default"] = f"setDefaultCommand(Command.noRequirements({g.co} -> {{ {a['off']}(); {g.co}.park(); }}).named(\"d\")); /*BUG*/"
    else:
        g.extra_bind.append(f"robot.{a['field']}.setDefaultCommand(robot.{b['field']}.{b['stop']}()); /*BUG*/")
    return {"預設指令"}


@bug("預設指令會讓馬達轉")
def _(g):
    m = g.r.choice(g.m)
    m["default"] = g.r.choice([f"setDefaultCommand(runRepeatedly(() -> {m['motor']}.setThrottle(0.3)).named(\"d\")); /*BUG*/", f"setDefaultCommand({m['spin']}(2.5)); /*BUG*/"])
    return {"預設指令"}


@bug("自然結束或中途離開沒停馬達")
def _(g):
    m = g.r.choice(g.m)
    m["default"] = ""
    body = g.r.choice(["<on> <co>.wait(Seconds.of(1));", "<on> if (<co>.waitUntil(<sensor>, Seconds.of(1)).timedOut()) { return; } <off>;",
                       "<on> while (!<ask>) { <co>.yield(); }", "<on> <co>.wait(Seconds.of(0.5)); if (<ask>) { <off>; }"])
    body = body.replace("<co>", g.co).replace("<on>", f"{m['motor']}.setThrottle(0.5);").replace("<off>", m["off"] + "()").replace("<ask>", m["ask"] + "()").replace("<sensor>", m["sensor"])
    m["extra"].append(f"public Command extra() {{ return run({g.co} -> {{ {body} }}).whenCanceled(this::{m['off']}).named(\"extra\"); }} /*BUG*/")
    return {"收尾"}


@bug("whenCanceled 反而啟動馬達")
def _(g):
    host(g, "private void push(double v) { MOTOR.setThrottle(v); } public Command extra() { return run(<co> -> { <on> <co>.park(); }).whenCanceled(" + g.r.choice(["() -> push(0.5)", "() -> MOTOR.setThrottle(1)"]) + ").named(\"extra\"); } /*BUG*/")
    return {"收尾"}


@bug("用 finally 收尾")
def _(g):
    host(g, "public Command extra() { return run(<co> -> { try { <on> <co>.wait(Seconds.of(1)); } finally { <off>; } }).named(\"extra\"); } /*BUG*/")
    return {"收尾"}


@bug("按鍵沒有包 on")
def _(g):
    m = g.r.choice(g.m)
    k = g.r.choice(["onTrue", "whileTrue", "toggleOnTrue"])
    if g.r.random() < 0.5:
        g.extra_bind.append(f"robot.driver.{g.button[3]}().{k}(robot.{g.finite(m)}); /*BUG*/")
    else:
        g.extra_bind.append("more(robot);")
        g.extra_opmode.append(f"private void more(Robot robot) {{ Trigger t = robot.driver.{g.button[3]}(); t.{k}(robot.{g.finite(m)}); }} /*BUG*/")
    return {"重複綁定"}


@bug("同一個按鍵綁兩個互搶的命令")
def _(g):
    m = g.r.choice(g.m)
    b = g.button[4]
    if g.r.random() < 0.5:
        g.extra_bind.append(f"on(robot.driver.{b}()).whileTrue(robot.{g.endless(m)}); on(robot.driver.{b}()).onTrue(robot.{g.finite(m)}); /*BUG*/")
    else:
        g.extra_bind.append(f"var t = on(robot.driver.{b}()); t.onTrue(robot.{g.finite(m)}); t.onTrue(robot.{g.endless(m)}); /*BUG*/")
    return {"搶機構"}


@bug("組合條件放進 on 裡面")
def _(g):
    m = g.r.choice(g.m)
    c = g.r.choice([".debounce(Seconds.of(0.1))", f".and(robot.driver.{g.button[5]}())", ".negate()"])
    g.extra_bind.append(f"on(robot.driver.{g.button[3]}(){c}).onTrue(robot.{g.finite(m)}); /*BUG*/")
    return {"按鍵失效"}


@bug("在建構子就開始自動流程")
def _(g):
    g.auto_start = False
    return {"排程器"}


@bug("排程器沒跑或跑兩次")
def _(g):
    g.robot_body = g.r.choice(["", "Scheduler.getDefault().run(); Scheduler.getDefault().run();", "Scheduler s = Scheduler.getDefault(); s.run();\n    Runnable again = s::run; again.run();"])
    return {"排程器"}


@bug("在 periodic 裡綁定")
def _(g):
    m = g.r.choice(g.m)
    g.robot_body += f" driver.{g.button[3]}().onTrue({g.finite(m)}); /*BUG*/"
    return {"綁定"}


@bug("機構裡寫 periodic")
def _(g):
    host(g, "public void periodic() { if (<ask>) { <off>; } } /*BUG*/")
    return {"週期"}


@bug("等待沒有逾時")
def _(g):
    m = g.r.choice(g.m)
    flow(g, [f"{g.co}.waitUntil({g.r.choice([m['field'] + '::' + m['ask'], '() -> ' + m['field'] + '.' + m['ask'] + '()'])}); /*BUG*/"])
    return {"逾時"}


@bug("命令建立了卻沒用")
def _(g):
    m = g.r.choice(g.m)
    flow(g, [f"{g.finite(m)}; /*BUG*/", f"{g.co}.wait({g.sec()});"])
    return {"命令"}


@bug("用到外層的 coroutine")
def _(g):
    host(g, "public Command extra() { return Command.noRequirements(<co> -> { <co>.await(run(inner -> { <co>.yield(); }).named(\"in\")); }).named(\"extra\"); } /*BUG*/")
    return {"協程"}


@bug("park 後面還有程式")
def _(g):
    host(g, "public Command extra() { return run(<co> -> { <on> <co>.park(); <off>; }).whenCanceled(this::OFF).named(\"extra\"); } /*BUG*/")
    return {"協程"}


@bug("v2 寫法")
def _(g):
    k = g.r.randint(0, 6)
    if k == 0:
        host(g, "public Object extra() { return new org.wpilib.command2.InstantCommand(() -> <off>); } /*BUG*/")
    elif k == 1:
        host(g, "public Object extra() { return this.runOnce(() -> <off>); } /*BUG*/")
    elif k == 2:
        host(g, "public Object extra() { return Commands.sequence(extra2()); } Command extra2() { return idle(); } /*BUG*/")
    elif k == 3:
        host(g, "public Command extra() { return run(<co> -> <off>).finallyDo(() -> <off>).named(\"x\"); } /*BUG*/")
    elif k == 4:
        host(g, "public void extra() { addRequirements(this); } /*BUG*/")
    elif k == 5:
        host(g, "public void extra() { idle().schedule(); } /*BUG*/")
    else:
        host(g, "public Object extra() { return edu.wpi.first.wpilibj2.command.Commands.none(); } /*BUG*/")
    return {"V2", "找不到"}


@bug("2026 舊名稱")
def _(g):
    m = g.r.choice(g.m)
    k = g.r.randint(0, 7)
    b = "robot.driver"
    if k == 0:
        g.extra_bind.append(f"on({b}.{g.r.choice(['povUp', 'povDown', 'povLeft', 'povRight', 'a', 'b', 'x', 'y'])}()).onTrue(robot.{g.finite(m)}); /*BUG*/")
    elif k == 1:
        g.extra_bind.append(f"double v = {b}.{g.r.choice(['getRightTriggerAxis', 'getLeftTriggerAxis'])}(); /*BUG*/")
    elif k == 2:
        m["extra"].append(f"void old() {{ {m['motor']}.set(0.0); }} /*BUG*/")
    elif k == 3:
        g.extra_bind.append(f"on({b}.{g.button[3]}()).debounce(0.2).onTrue(robot.{g.finite(m)}); /*BUG*/")
    elif k == 4:
        g.extra_bind.append("org.wpilib.smartdashboard.SmartDashboard.putNumber(\"a\", 1); /*BUG*/")
    elif k == 5:
        g.extra_bind.append("var c = org.wpilib.driverstation.DriverStation.getAlliance(); /*BUG*/")
    elif k == 6:
        g.extra_bind.append("var z = org.wpilib.math.geometry.Rotation2d.kZero; /*BUG*/")
    else:
        g.extra_bind.append("org.wpilib.math.kinematics.ChassisSpeeds s = null; /*BUG*/")
    return {"找不到", "V2", "單位", "參數", "編譯"}


@bug("單位寫成數字")
def _(g):
    m = g.r.choice(g.m)
    s = g.r.choice([f"{g.co}.wait(0.5);", f"{g.co}.waitUntil(() -> true, 2);", f"{g.co}.await({m['field']}.{m['timed']}(3, 0.5));", f"{g.co}.await({m['field']}.{m['spin']}(3).withTimeout(1.5));"])
    flow(g, [s + " /*BUG*/"])
    return {"單位", "參數"}


@bug("漏寫 named")
def _(g):
    host(g, "public Command extra() { return run(<co> -> { <on> <co>.park(); }).whenCanceled(this::OFF); } /*BUG*/")
    return {"命名"}


@bug("捏造不存在的方法")
def _(g):
    m = g.r.choice(g.m)
    s = g.r.choice([f"{g.co}.waitFor(() -> true);", f"{g.co}.sleep(Seconds.of(1));", f"{g.co}.awaitCommand({g.finite(m)});", f"{g.co}.delay(1);", f"{m['field']}.{m['spin']}Forever();", f"{g.co}.forkAll({g.finite(m)});"])
    flow(g, [s + " /*BUG*/"])
    return {"找不到", "參數"}


@bug("語法或型別錯誤")
def _(g):
    host(g, g.r.choice(["int extra() { } /*BUG*/", "int extra() { return \"1\"; } /*BUG*/", "void extra() { int q; System.out.println(q); } /*BUG*/", "void extra() { <off> } /*BUG*/", "void extra() { return 1; } /*BUG*/", "void extra() { throw new Exception(); } /*BUG*/"]))
    return {"編譯"}


@bug("套件和資料夾不一致")
def _(g):
    g.wrong_package = True
    return {"套件"}


@bug("關掉官方檢查")
def _(g):
    host(g, "@SuppressWarnings(" + g.r.choice(['"all"', '"WPILib.CoroutineYieldInLoop"', '{"unused", "all"}']) + ") public Command extra() { return idle(); } /*BUG*/")
    return {"官方檢查"}


@bug("太早讀聯盟顏色")
def _(g):
    m = g.r.choice(g.m)
    if g.r.random() < 0.5:
        g.extra_opmode.append("private final Object side = org.wpilib.driverstation.MatchState.getAlliance(); /*BUG*/")
    else:
        g.extra_bind.append("var side = org.wpilib.driverstation.MatchState.getAlliance(); /*BUG*/")
    return {"聯盟"}


def make(seed, kind):
    g = Gen(seed)
    rules = BUGS[kind](g) if kind else None
    for m in g.m:
        m["extra"] = [x.replace("this::OFF", "this::" + m["off"]).replace("MOTOR", m["motor"]) for x in m["extra"]]
    g.build()
    if getattr(g, "wrong_package", False):
        k = f"routines/{g.rio}.java"
        g.files[k] = g.files[k].replace(f"package {g.root}.routines;", f"package {g.root}.commands;", 1)
    return g, rules


def check(root, *extra):
    """回傳 {題目資料夾: 報告}。"""
    r = subprocess.run([tool("java"), "-jar", str(JAR), "--many", str(root), *extra], capture_output=True, text=True, encoding="utf-8")
    parts = re.split(r"(?m)^=== (?=\S+$)", r.stdout)[1:]
    return {p.split("\n", 1)[0]: p.split("\n", 1)[1] for p in parts}


def findings(report):
    return re.findall(r"- \[(.+?)\] (.+?):(\d+)(?:（同樣問題還在第 (.+?) 行）)?\n  問題：(.*)", report)


def by_level(report):
    """[(等級, 規則, 檔案, 行號, 問題)]，等級是 必改／請確認／提醒；合併顯示的行號會展開。"""
    out, level = [], ""
    for block in re.split(r"(?m)^(?=[❌⚠💡⬜🔕])", report):
        head = block.split("\n", 1)[0]
        level = next((k for k in ("必改", "請確認", "提醒") if k in head), None)
        if level:
            for rule, path, line, more, text in findings(block):
                for n in [line] + re.findall(r"\d+", more or ""):
                    out.append((level, rule, path, int(n), text))
    return out


def main():
    ap = argparse.ArgumentParser(description="隨機出題，量檢查器的檢出率與誤報率")
    ap.add_argument("--seed", type=int, default=int(time.time()))
    ap.add_argument("--per", type=int, default=6, help="每種錯誤出幾題")
    ap.add_argument("--clean", type=int, default=40, help="正確專案幾個")
    ap.add_argument("--keep", type=pathlib.Path, help="把考卷留在這個資料夾")
    ap.add_argument("--show", action="store_true", help="漏掉或誤報時印出完整報告")
    a = ap.parse_args()
    root = a.keep or pathlib.Path(tempfile.mkdtemp())
    root.mkdir(parents=True, exist_ok=True)
    plan = {}
    for i in range(a.clean):
        plan[f"ok-{i:04d}"] = (None, f"{a.seed}/ok/{i}")
    for k, kind in enumerate(BUGS):
        for i in range(a.per):
            plan[f"bug-{k:02d}-{i:04d}"] = (kind, f"{a.seed}/{kind}/{i}")
    want = {}
    for name, (kind, seed) in plan.items():
        g, rules = make(seed, kind)
        g.write(root / name)
        marks = {(f, n + 1) for f, t in g.files.items() for n, l in enumerate(t.split("\n")) if "/*BUG*/" in l}
        want[name] = (kind, rules, marks)
    t0 = time.time()
    reports = check(root)
    spent = time.time() - t0
    miss, wrong, noise, line_ok, total = {}, [], [], 0, 0
    for name, (kind, rules, marks) in want.items():
        rep = reports.get(name, "")
        fs = findings(rep)
        if kind is None:
            if "必改 0、請確認 0、" not in rep or any(f[0] != "逾時" for f in fs):  # 沒寫逾時只是提醒，不算誤報
                wrong.append((name, rep))
            continue
        total += 1
        hit = [f for f in fs if f[0] in rules]
        if not hit:
            miss.setdefault(kind, []).append((name, rep))
            continue
        if not marks or any(p.endswith(f) and (int(n) == ln or str(ln) in re.split("、", more or "")) for _, p, n, more, _ in hit for f, ln in marks):
            line_ok += 1
        other = [f for f in fs if f[0] not in rules and f[0] != "逾時"]
        if other:
            noise.append((name, kind, other))
    for kind in BUGS:
        print(f"{a.per - len(miss.get(kind, []))}/{a.per}  {kind}" + ("" if kind not in miss else "　漏掉：" + "、".join(n for n, _ in miss[kind])))
    got = total - sum(map(len, miss.values()))
    print(f"\n種子 {a.seed}：抓到 {got}/{total}（{got / total:.1%}），其中指到正確那一行 {line_ok}；正確專案誤報 {len(wrong)}/{a.clean}；{len(plan)} 個專案共 {spent:.1f} 秒")
    if noise:
        print(f"另外多報了別的規則的有 {len(noise)} 題：" + "；".join(sorted({f"{k}→{'、'.join(sorted({o[0] for o in ot}))}" for _, k, ot in noise})))
    if a.show:
        for kind, l in miss.items():
            for n, rep in l:
                print("\n##### 漏掉", kind, n, "\n" + rep)
        for n, rep in wrong:
            print("\n##### 誤報", n, "\n" + rep)
    if not a.keep:
        shutil.rmtree(root, ignore_errors=True)
    return not miss and not wrong


if __name__ == "__main__":
    sys.exit(not main())
