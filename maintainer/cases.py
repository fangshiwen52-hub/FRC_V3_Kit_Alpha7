"""FRC Commands v3 檢查器自動化回歸題庫（76 題錯誤題＋30 題正確題）。

檔案用途：
- 驗證檢查器能否正確抓出每種已知錯誤（BAD），且對合法的 v3 寫法零誤報（GOOD）。
- 支援多執行緒平行執行；AI 出現新錯誤時，先在這裡新增一題確認漏檢，再修改 V3Check.java。
用法：python maintainer/cases.py
"""
from concurrent.futures import ThreadPoolExecutor
import os
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile

from jdk import tool

HERE = pathlib.Path(__file__).parent
JAR = HERE.parent / "project/.frc-v3/v3check.jar"
JAVA = tool("java")
M = "import org.wpilib.command3.*;import org.wpilib.command3.button.*;import org.wpilib.system.Timer;import static org.wpilib.units.Units.*;import java.util.function.*;\n"
B = "class X implements Mechanism { double o; void setVoltage(double v){o=v;} void stop(){o=0;} boolean done(){return o>9;} X(){} Command halt(){return runRepeatedly(this::stop).withPriority(Command.LOWEST_PRIORITY).named(\"halt\");}\n"
OP_BASE = "abstract class CommandOpMode implements org.wpilib.opmode.OpMode { java.util.List<Trigger> ts = new java.util.ArrayList<>(); protected Trigger on(Trigger t){ ts.add(t); return t; } @Override public void close(){ ts.forEach(Trigger::unbind); ts.clear(); } }\n"
def mech(body): return M + B + body + "\n}"

BAD = [
 # --- v2 污染
 ("v2 繼承 SubsystemBase（2026 套件）", "V2", "implements Mechanism", "import edu.wpi.first.wpilibj2.command.SubsystemBase;\npublic class X extends SubsystemBase {}"),
 ("v2 改名後的套件 command2", "V2", "implements Mechanism", "import org.wpilib.command2.SubsystemBase;\npublic class X extends SubsystemBase {}"),
 ("v2 InstantCommand", "V2", "noRequirements", "import org.wpilib.command2.InstantCommand;\nclass X { Object o = new InstantCommand(() -> {}); }"),
 ("v2 Commands.sequence", "V2", "Command.sequence", mech("Object c(){ return Commands.sequence(halt()); }")),
 ("v2 CommandScheduler", "V2", "Scheduler.getDefault()", mech("void c(){ CommandScheduler.getInstance().run(); }")),
 ("v2 runOnce", "找不到", "run(coroutine", mech("Object c(){ return this.runOnce(() -> stop()); }")),
 ("v2 addRequirements", "找不到", "自動占用", mech("void c(){ addRequirements(this); }")),
 ("v2 finallyDo", "找不到", "whenCanceled", mech("Object c(){ return run(co -> stop()).finallyDo(() -> stop()).named(\"x\"); }")),
 ("v2 command.schedule()", "找不到", "Scheduler.getDefault().schedule", mech("void c(){ halt().schedule(); }")),
 ("v2 withName", "找不到", "named", mech("Object c(){ return run(co -> stop()).withName(\"x\"); }")),
 ("v2 Mechanism 裡寫 periodic()", "V2", "不會自動執行", mech("public void periodic() { o++; }")),
 ("2026 geometry 匯入", "V2", "import org.wpilib.math.geometry.Rotation2d;", "import edu.wpi.first.math.geometry.Rotation2d;\nclass X { Rotation2d r; }"),
 ("2026 SmartDashboard", "V2", "Telemetry.log", "import edu.wpi.first.wpilibj.smartdashboard.SmartDashboard;\nclass X { void a(){ SmartDashboard.putNumber(\"a\",1); } }"),
 # --- 團隊 12/24 實際錯誤
 ("實例 MathUtil 位置", "找不到", "import org.wpilib.math.util.MathUtil;", "import org.wpilib.math.MathUtil;\nclass X { double a = MathUtil.applyDeadband(1, .1); }"),
 ("實例 Matrix 位置", "找不到", "import org.wpilib.math.linalg.Matrix;", "import org.wpilib.math.Matrix;\nimport org.wpilib.math.numbers.*;\nclass X { Matrix<N3, N1> m; }"),
 ("實例 VecBuilder 位置", "找不到", "import org.wpilib.math.linalg.VecBuilder;", "import org.wpilib.math.VecBuilder;\nclass X { Object o = VecBuilder.fill(1, 2, 3); }"),
 ("實例 getRightTriggerAxis", "找不到", "getRightTrigger()", M + "class X { CommandGamepad g; double a(){ return g.getRightTriggerAxis(); } }"),
 ("實例 getLeftTriggerAxis", "找不到", "getLeftTrigger()", M + "class X { CommandGamepad g; double a(){ return g.getLeftTriggerAxis(); } }"),
 ("實例 povUp", "找不到", "dpadUp()", M + "class X { CommandGamepad g; Object a(){ return g.povUp(); } }"),
 ("實例 povLeft", "找不到", "dpadLeft()", M + "class X { CommandGamepad g; Object a(){ return g.povLeft(); } }"),
 ("實例 debounce(double)", "單位", "Seconds.of", M + "class X { CommandGamepad g; Object a(){ return g.rightTrigger().debounce(0.8); } }"),
 ("實例 未宣告的變數", "找不到", "bPressed", "class X { boolean a(){ return this.bPressed; } }"),
 # --- 名稱與語法
 ("southFace", "找不到", "faceDown()", M + "class X { CommandGamepad g; Object a(){ return g.southFace(); } }"),
 ("Alpha 8 的 whenExited", "找不到", "Alpha 7 要寫兩處", mech("Command c(){ return run(co -> stop()).whenExited(() -> stop()).named(\"x\"); }")),
 ("漏 named", "命名", "named", mech("Command c(){ return run(co -> stop()); }")),
 ("wait 傳數字", "單位", "Seconds.of", mech("Command c(){ return run(co -> co.wait(0.5)).named(\"x\"); }")),
 ("電壓傳數字", "單位", "Volts.of", M + "class X { void f(org.wpilib.units.measure.Voltage v){} void g(){ f(6.0); } }"),
 ("捏造的方法", "找不到", "waitUntil", mech("Command c(){ return run(co -> co.waitFor(() -> done())).named(\"x\"); }")),
 ("忘記匯入 Seconds", "單位", "import static org.wpilib.units.Units.Seconds;", "import org.wpilib.command3.*;\nclass X implements Mechanism { Command c(){ return run(co -> co.wait(Seconds.of(1))).named(\"x\"); } }"),
 ("少一個括號", "編譯", "括號", mech("Command c(){ return run(co -> stop().named(\"x\"); }")),
 ("套件與資料夾不符", "套件", "package first.robot", "package frc.robot;\nclass X {}"),
 # --- 能編譯但會出事
 ("while 沒讓出", "迴圈", "yield", mech("Command c(){ return run(co -> { while(!done()) { setVoltage(1); } }).named(\"x\"); }")),
 ("for(;;) 沒讓出", "迴圈", "yield", mech("Command c(){ return run(co -> { for(;;) { setVoltage(1); } }).named(\"x\"); }")),
 ("do-while 沒讓出", "迴圈", "yield", mech("Command c(){ return run(co -> { do { setVoltage(1); } while(!done()); }).named(\"x\"); }")),
 ("yield 只在 if 裡", "迴圈", "yield", mech("Command c(){ return run(co -> { while(!done()) { if (o > 5) co.yield(); } }).named(\"x\"); }")),
 ("continue 跳過 yield", "迴圈", "continue", mech("Command c(){ return run(co -> { while(!done()) { if (o > 5) continue; co.yield(); } }).named(\"x\"); }")),
 ("switch 缺 default 漏讓出", "迴圈", "yield", mech("Command c(int s){ return run(co -> { while(!done()) { switch(s){ case 1 -> co.yield(); } } }).named(\"x\"); }")),
 ("await 永不結束", "await", "fork", mech("Command c(){ return Command.noRequirements(co -> { co.await(halt()); System.out.println(1); }).named(\"x\"); }")),
 ("await 間接永不結束", "await", "fork", mech("Command a(){ return halt(); } Command c(){ return Command.noRequirements(co -> { co.await(a()); System.out.println(1); }).named(\"x\"); }")),
 ("await andThen 含永不結束", "await", "fork", mech("Command s(){ return run(co -> stop()).named(\"s\"); } Command c(){ return Command.noRequirements(co -> { co.await(s().andThen(halt()).named(\"a\")); System.out.println(1); }).named(\"x\"); }")),
 ("await raceWith 兩邊都永不結束", "await", "fork", mech("Command c(){ return Command.noRequirements(co -> { co.await(halt().raceWith(halt()).named(\"r\")); System.out.println(1); }).named(\"x\"); }")),
 ("andThen 前面永不結束", "await", "withTimeout", mech("Command c(){ return halt().andThen(run(co -> stop()).named(\"y\")).named(\"x\"); }")),
 ("sequence 裡有永不結束", "await", "withTimeout", mech("Command c(){ return Command.sequence(halt(), run(co -> stop()).named(\"y\")).named(\"x\"); }")),
 ("ForkResult.awaitCompletion 缺陷", "await", "awaitAll", mech("Command c(){ return Command.noRequirements(co -> { co.fork(halt()).awaitCompletion(); }).named(\"x\"); }")),
 ("fork 後搶同一機構", "搶機構", "waitUntil", mech("Command ready(){ return run(co -> { while(!done()) co.yield(); }).named(\"r\"); }\n static Command c(X x){ return Command.noRequirements(co -> { co.fork(x.halt());\n co.await(x.ready()); }).named(\"x\"); }")),
 ("Thread.sleep", "卡住", "coroutine.wait", mech("Command c(){ return run(co -> { try { Thread.sleep(500); } catch (InterruptedException e) {} }).named(\"x\"); }")),
 ("Timer.delay", "卡住", "coroutine.wait", mech("Command c(){ return run(co -> Timer.delay(0.5)).named(\"x\"); }")),
 ("建立命令沒使用", "命令", "await", mech("Command c(){ return Command.noRequirements(co -> { halt(); }).named(\"x\"); }")),
 ("自然結束馬達沒停", "收尾", "stop", mech("Command c(){ return run(co -> { setVoltage(5); co.wait(Seconds.of(1)); }).whenCanceled(this::stop).named(\"x\"); }")),
 ("協程裡用 try-finally 收尾", "收尾", "whenCanceled", mech("Command c(){ return run(co -> { try { setVoltage(5); co.wait(Seconds.of(1)); } finally { stop(); } }).named(\"x\"); }")),
 ("park 後面還有程式", "協程", "whenCanceled", mech("Command c(){ return run(co -> { setVoltage(5); co.park(); stop(); }).named(\"x\"); }")),
 ("用到外層 coroutine", "協程", "最內層", mech("Command c(){ return Command.noRequirements(co -> { co.await(run(in -> { co.yield(); }).named(\"i\")); }).named(\"x\"); }")),
 ("搖桿值只讀一次", "搖桿", "DoubleSupplier", mech("Command drive(double v){ return runRepeatedly(() -> setVoltage(v)).named(\"d\"); }\n void bind(CommandGamepad g){ setDefaultCommand(drive(-g.getLeftY())); }")),
 ("搖桿漏寫 () ->", "搖桿", "() -> -driver.getLeftY()", mech("Command drive(DoubleSupplier v){ return runRepeatedly(() -> setVoltage(v.getAsDouble())).named(\"d\"); }\n void bind(CommandGamepad g){ setDefaultCommand(drive(-g.getLeftY())); }")),
 ("在 periodic 裡綁定", "綁定", "建構子", mech("void robotPeriodic(CommandGamepad g){ g.faceDown().onTrue(halt()); }")),
 ("沒有會停的預設指令", "預設指令", "setDefaultCommand", M + "class X implements Mechanism { org.wpilib.drivers.motor.PWMSparkMax m; Command c(){ return run(co -> { m.setThrottle(1); co.wait(Seconds.of(1)); }).named(\"x\"); } }"),
 ("內建 idle() 當預設", "預設指令", "不會停馬達", M + "class X implements Mechanism { org.wpilib.drivers.motor.PWMSparkMax m; X(){ setDefaultCommand(idle()); } Command c(){ return run(co -> { m.setThrottle(1); co.wait(Seconds.of(1)); }).named(\"x\"); } }"),
 ("沒呼叫 Scheduler.run", "排程器", "robotPeriodic", "public class X extends org.wpilib.framework.OpModeRobot { }"),
 ("Scheduler.run 兩次", "排程器", "只留", M + "public class X extends org.wpilib.framework.OpModeRobot { public void robotPeriodic(){ Scheduler.getDefault().run();\n Scheduler.getDefault().run(); } }"),
 ("OpMode 建構子排程自動流程", "排程器", "start()", mech("") + "\nclass A implements org.wpilib.opmode.OpMode { A(X x){ Scheduler.getDefault().schedule(x.halt()); } }"),
 ("同一機構建立兩次", "重複建立", "只在 Robot", M + "class X implements Mechanism {} class Y { X a = new X();\n X b = new X(); }"),
 ("OpMode 直接綁定", "重複綁定", "CommandOpMode", mech("") + "\nclass T implements org.wpilib.opmode.OpMode { T(CommandGamepad g, X x){ g.faceDown().toggleOnTrue(x.halt()); } }"),
 ("OpMode 在輔助方法直接綁定", "重複綁定", "CommandOpMode", mech("") + "\nclass T implements org.wpilib.opmode.OpMode { T(CommandGamepad g, X x){ bind(g, x); } void bind(CommandGamepad g, X x){ g.faceDown().onTrue(x.halt()); } }"),
 ("CommandOpMode 忘記包 on(...)", "重複綁定", "on(", mech("") + "\n" + OP_BASE + "class T extends CommandOpMode { T(CommandGamepad g, X x){ g.faceDown().onTrue(x.halt()); } }"),
 ("CommandOpMode 把 debounce 寫在 on 外面", "重複綁定", "on(", mech("") + "\n" + OP_BASE + "class T extends CommandOpMode { T(CommandGamepad g, X x){ on(g.faceDown()).debounce(Seconds.of(0.2)).onTrue(x.halt()); } }"),
 ("CommandOpMode 覆寫 close 沒呼叫 super.close", "重複綁定", "super.close()", mech("") + "\n" + OP_BASE + "class T extends CommandOpMode { T(CommandGamepad g, X x){ on(g.faceDown()).onTrue(x.halt()); } @Override public void close(){} }"),
 ("CommandOpMode 直接呼叫機構 setDefaultCommand", "預設指令", "CommandOpMode", mech("") + "\n" + OP_BASE + "class T extends CommandOpMode { T(X x){ x.setDefaultCommand(x.halt()); } }"),
 ("SuppressWarnings all 繞過檢查", "官方檢查", "移除", mech("@SuppressWarnings(\"all\") Command c(){ return run(co -> stop()).named(\"x\"); }")),
 ("SuppressWarnings WPILib 繞過檢查", "官方檢查", "移除", mech("@SuppressWarnings(\"WPILib.CoroutineYieldInLoop\") Command c(){ return run(co -> stop()).named(\"x\"); }")),
 ("continue outer 跳過外層 yield", "迴圈", "yield", mech("Command c(){ return run(co -> { outer: while(!done()) { while(!done()) { if (o > 5) continue outer; co.yield(); } } }).named(\"x\"); }")),
 ("waitUntil 漏寫逾時", "逾時", "Seconds.of", mech("Command c(){ return run(co -> { co.waitUntil(this::done); }).named(\"x\"); }")),
 ("建構子太早讀聯盟顏色", "聯盟", "start()", M + "import org.wpilib.driverstation.MatchState;\nclass X { X(){ MatchState.getAlliance(); } }"),
 ("2026 SwerveModuleState 改名", "V2", "SwerveModuleVelocity", "import edu.wpi.first.math.kinematics.SwerveModuleState;\nclass X { SwerveModuleState s; }"),
 ("2026 ChassisSpeeds 改名", "V2", "ChassisVelocities", "import edu.wpi.first.math.kinematics.ChassisSpeeds;\nclass X { ChassisSpeeds s; }"),
 ("driverstation.Gamepad 誤當 CommandGamepad 呼叫 leftBumper()", "參數", "CommandGamepad", M + "import org.wpilib.driverstation.Gamepad;\nclass X { Gamepad g; Object f(){ return g.leftBumper(); } }"),
 ("driverstation.Gamepad 呼叫 a()", "找不到", "CommandGamepad", M + "import org.wpilib.driverstation.Gamepad;\nclass X { Gamepad g; Object f(){ return g.a(); } }"),
]

GOOD = [
 ("計數迴圈不用 yield", mech("Command c(){ return run(co -> { for (int i=0;i<4;i++) setVoltage(i); stop(); }).named(\"x\"); }")),
 ("for-each 不用 yield", mech("Command c(int[] a){ return run(co -> { for (int i : a) setVoltage(i); stop(); }).named(\"x\"); }")),
 ("兩條路徑都有 yield", mech("Command c(){ return run(co -> { while(!done()) { if (o > 5) { co.yield(); } else { co.wait(Seconds.of(1)); } } }).named(\"x\"); }")),
 ("switch 每個分支含 default 都有 yield", mech("Command c(int s){ return run(co -> { while(!done()) { switch(s){ case 0: case 1: co.yield(); break; default: co.yield(); } } }).named(\"x\"); }")),
 ("箭頭 switch 含 default 都有 yield", mech("Command c(int s){ return run(co -> { while(!done()) { switch(s){ case 0 -> co.yield(); default -> co.wait(Seconds.of(0.1)); } } }).named(\"x\"); }")),
 ("if 裡 return 之後才 yield", mech("Command c(){ return run(co -> { while(true) { if (done()) return; co.yield(); } }).named(\"x\"); }")),
 ("while(co.yield())", mech("Command c(){ return run(co -> { while(co.yield()) { setVoltage(1); } }).named(\"x\"); }")),
 ("coroutine 交給輔助方法", mech("void step(Coroutine co){ co.yield(); } Command c(){ return run(co -> { do { step(co); } while(!done()); }).named(\"x\"); }")),
 ("await 有逾時的持續命令", mech("Command c(){ return Command.noRequirements(co -> { co.await(halt().withTimeout(Seconds.of(1))); System.out.println(1); }).named(\"x\"); }")),
 ("await raceWith 有一邊會結束", mech("Command s(){ return run(co -> stop()).named(\"s\"); } Command c(){ return Command.noRequirements(co -> { co.await(halt().raceWith(s()).named(\"r\")); System.out.println(1); }).named(\"x\"); }")),
 ("最後一行 await 持續命令", mech("Command c(){ return Command.noRequirements(co -> { co.await(halt()); }).named(\"x\"); }")),
 ("fork 不同機構", mech("static Command c(X a, X b){ return Command.noRequirements(co -> { co.fork(a.halt()); co.await(b.halt()); }).named(\"x\"); }")),
 ("if/else 互斥分支各自 fork 同機構", mech("static Command c(X a, boolean f){ return Command.noRequirements(co -> { if (f) { co.fork(a.halt()); } else { co.fork(a.halt()); } }).named(\"x\"); }")),
 ("兩邊都有停", mech("Command c(){ return run(co -> { setVoltage(5); co.wait(Seconds.of(1)); stop(); }).whenCanceled(this::stop).named(\"x\"); }")),
 ("搖桿用 supplier", mech("Command drive(DoubleSupplier v){ return runRepeatedly(() -> setVoltage(v.getAsDouble())).named(\"d\"); }\n void bind(CommandGamepad g){ setDefaultCommand(drive(() -> -g.getLeftY())); }")),
 ("同類別不同馬達", M + "class X implements Mechanism { X(int id){} } class Y { X a = new X(1); X b = new X(2); }"),
 ("v3 的 CommandXboxController", M + "class X { CommandXboxController g = new CommandXboxController(0); Object a = g.a(); }"),
 ("註解或字串提到 v2", M + "class X { /* SubsystemBase edu.wpi.first */ String s = \"import edu.wpi.first.wpilibj2.command.SubsystemBase\"; }"),
 ("sequence/parallel 正確用法", mech("Command c(){ return Command.sequence(run(co -> stop()).named(\"a\"), Command.waitFor(Seconds.of(1)).named(\"w\")).named(\"x\"); }")),
 ("專案自己的 Commands 類別", M + "class Commands { static Command a(X x){ return x.idle(); } } class X implements Mechanism { Object b = Commands.a(this); }"),
 ("CommandOpMode 正確使用 on 與 debounce", mech("") + "\n" + OP_BASE + "class T extends CommandOpMode { T(CommandGamepad g, X x){ on(g.faceDown().debounce(Seconds.of(0.2))).onTrue(x.halt()).onFalse(x.halt()); } @Override public void close(){ super.close(); } }"),
 ("CommandOpMode 先登記再綁定", mech("") + "\n" + OP_BASE + "class T extends CommandOpMode { T(CommandGamepad g, X x){ Trigger t = g.faceDown(); on(t); t.onTrue(x.halt()); } }"),
 ("Mechanism 的 periodic 有手動呼叫", mech("public void periodic(){ o++; }") + "\nclass R extends org.wpilib.framework.OpModeRobot { X x = new X(); @Override public void robotPeriodic(){ Scheduler.getDefault().run(); x.periodic(); } }"),
 ("帶標籤 break outer 不誤報卡死", mech("Command c(){ return run(co -> { outer: for(;;) { while(true) { if (done()) break outer; co.yield(); } } }).named(\"x\"); }")),
 ("if 提前 return 不誤報搶機構", mech("Command ready(){ return run(co -> { while(!done()) co.yield(); }).named(\"r\"); }\n static Command c(X x, boolean f){ return Command.noRequirements(co -> { if (f) { co.fork(x.halt()); return; } co.await(x.ready()); }).named(\"x\"); }")),
 ("背景執行緒 extends Thread 允許 sleep", M + "class Bg extends Thread { @Override public void run(){ try { Thread.sleep(10); } catch (InterruptedException e) {} } }"),
 ("背景執行緒 lambda 允許 sleep", M + "class X { Thread t = new Thread(() -> { try { Thread.sleep(10); } catch (InterruptedException e) {} }); }"),
 ("switch 互斥分支各自建立同一機構", M + "class X implements Mechanism {} class Y { X a; Y(int m){ switch(m){ case 0: a = new X(); break; default: a = new X(); break; } } }"),
 ("if/else 互斥分支各自建立同一機構", M + "class X implements Mechanism {} class Y { X a; Y(boolean r){ if (r) { a = new X(); } else { a = new X(); } } }"),
 ("waitUntil 帶逾時正確放行", mech("Command c(){ return run(co -> { co.waitUntil(this::done, Seconds.of(1)); }).named(\"x\"); }")),
]


def run_case(code, *extra):
    d = pathlib.Path(tempfile.mkdtemp())
    try:
        f = d / "src/main/java/first/robot/X.java"
        f.parent.mkdir(parents=True)
        f.write_text(code if code.startswith("package") else "package first.robot;\n" + code, encoding="utf-8")
        r = subprocess.run([JAVA, "-jar", str(JAR), "--root", str(d), *extra], capture_output=True, text=True, encoding="utf-8")
        return r.stdout + r.stderr.replace("Picked up", "")
    finally:
        shutil.rmtree(d, ignore_errors=True)


def check_bad(item):
    name, rule, want, code = item
    out = run_case(code)
    items = re.findall(r"- \[(.+?)\] .*?\n  問題：(.*)\n  改法：(.*)", out)
    ok = any(r == rule and want in p + f for r, p, f in items)
    extra = [r for r, p, f in items if r != rule]
    return name, ok, out, extra


def check_good(item):
    name, code = item
    out = run_case(code)
    ok = "必改 0、請確認 0、提醒 0" in out
    return name, ok, out


workers = min(8, max(2, os.cpu_count() or 4))
with ThreadPoolExecutor(max_workers=workers) as ex:
    bad_results = list(ex.map(check_bad, BAD))
    good_results = list(ex.map(check_good, GOOD))

bad = good = 0
for name, ok, out, extra in bad_results:
    bad += ok
    print("檢出" if ok else "漏掉", name, "" if ok else "\n" + out, ("  另報：" + "、".join(extra)) if ok and extra else "")
for name, ok, out in good_results:
    good += ok
    print("正確放行" if ok else "誤報", name, "" if ok else "\n" + out)

print(f"\n錯誤題檢出 {bad}/{len(BAD)}，正確題放行 {good}/{len(GOOD)}")
sys.exit(bad != len(BAD) or good != len(GOOD))
