"""FRC Commands v3 檢查器自動化回歸題庫。

檔案用途：
- 驗證檢查器能否正確抓出每種已知錯誤（BAD），且對合法的 v3 寫法零誤報（GOOD）。
- AI 出現新錯誤時，先在這裡新增一題確認漏檢，再修改 V3Check.java。
用法：python maintainer/cases.py [版本 ...]（省略時，工具包內附的每個版本都跑）
"""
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
EXTRA = []  # 額外傳給檢查器的參數
M = "import org.wpilib.command3.*;import org.wpilib.command3.button.*;import org.wpilib.system.Timer;import static org.wpilib.units.Units.*;import java.util.function.*;\n"
B = "class X implements Mechanism { double o; void setVoltage(double v){o=v;} void stop(){o=0;} boolean done(){return o>9;} X(){} Command halt(){return runRepeatedly(this::stop).withPriority(Command.LOWEST_PRIORITY).named(\"halt\");}\n"
OP_OLD = "abstract class CommandOpMode implements org.wpilib.opmode.OpMode { java.util.List<Trigger> ts = new java.util.ArrayList<>(); protected Trigger on(Trigger t){ ts.add(t); return t; } @Override public void close(){ ts.forEach(Trigger::unbind); ts.clear(); } }\n"
_t = (HERE.parent / "project/.frc-v3/templates/first/robot/opmodes/CommandOpMode.java").read_text(encoding="utf-8")
OP_BASE = re.sub(r"(?m)^(package|import) .*\n", "", _t).replace("public abstract class", "abstract class")
MO = M + "import org.wpilib.event.EventLoop;import org.wpilib.driverstation.RobotState;import org.wpilib.opmode.OpMode;import java.util.ArrayList;import java.util.List;\n"
SPARK = "com.revrobotics.spark.SparkMax"
PWM = "org.wpilib.drivers.motor.PWMSparkMax"
def mech(body): return M + B + body + "\n}"
def opm(body): return MO + B + "\n}\n" + OP_BASE + body
def motor(body):
    """真的有馬達、也有會停的預設指令的機構。"""
    return mech(body).replace("double o;", "double o; " + PWM + " m;").replace("o=v;", "m.setVoltage(v);").replace("o=0;", "m.setThrottle(0);").replace("X(){}", "X(){ setDefaultCommand(halt()); }")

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
 ("v2 Mechanism 裡寫 periodic()", "週期", "不會自動執行", mech("public void periodic() { o++; }")),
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
 ("CommandOpMode 忘記包 on(...)", "重複綁定", "on(", opm("class T extends CommandOpMode { T(CommandGamepad g, X x){ g.faceDown().onTrue(x.halt()); } }")),
 ("Alpha 7 把組合條件放進 on(...)，換模式後失效", "按鍵失效", "on(g.faceDown()).debounce", opm("class T extends CommandOpMode { T(CommandGamepad g, X x){ on(g.faceDown().debounce(Seconds.of(0.2))).onTrue(x.halt()); } }")),
 ("CommandOpMode 覆寫 close 沒呼叫 super.close", "重複綁定", "super.close()", opm("class T extends CommandOpMode { T(CommandGamepad g, X x){ on(g.faceDown()).onTrue(x.halt()); } @Override public void close(){} }")),
 ("CommandOpMode 直接呼叫機構 setDefaultCommand", "預設指令", "CommandOpMode", opm("class T extends CommandOpMode { T(X x){ x.setDefaultCommand(x.halt()); } }")),
 ("SuppressWarnings all 繞過檢查", "官方檢查", "移除", mech("@SuppressWarnings(\"all\") Command c(){ return run(co -> stop()).named(\"x\"); }")),
 ("SuppressWarnings WPILib 繞過檢查", "官方檢查", "移除", mech("@SuppressWarnings(\"WPILib.CoroutineYieldInLoop\") Command c(){ return run(co -> stop()).named(\"x\"); }")),
 ("continue outer 跳過外層 yield", "迴圈", "yield", mech("Command c(){ return run(co -> { outer: while(!done()) { while(!done()) { if (o > 5) continue outer; co.yield(); } } }).named(\"x\"); }")),
 ("waitUntil 漏寫逾時", "逾時", "Seconds.of", mech("Command c(){ return run(co -> { co.waitUntil(this::done); }).named(\"x\"); }")),
 ("建構子太早讀聯盟顏色", "聯盟", "start()", M + "import org.wpilib.driverstation.MatchState;\nclass X { X(){ MatchState.getAlliance(); } }"),
 ("2026 SwerveModuleState 改名", "V2", "SwerveModuleVelocity", "import edu.wpi.first.math.kinematics.SwerveModuleState;\nclass X { SwerveModuleState s; }"),
 ("2026 ChassisSpeeds 改名", "V2", "ChassisVelocities", "import edu.wpi.first.math.kinematics.ChassisSpeeds;\nclass X { ChassisSpeeds s; }"),
 ("driverstation.Gamepad 誤當 CommandGamepad 呼叫 leftBumper()", "參數", "CommandGamepad", M + "import org.wpilib.driverstation.Gamepad;\nclass X { Gamepad g; Object f(){ return g.leftBumper(); } }"),
 ("driverstation.Gamepad 呼叫 a()", "找不到", "CommandGamepad", M + "import org.wpilib.driverstation.Gamepad;\nclass X { Gamepad g; Object f(){ return g.a(); } }"),
 # --- 12/29 聯合審查與加強
 ("不寫 import，直接用 2026 完整名稱", "V2", "org.wpilib.system.Timer", "class X { void a(){ edu.wpi.first.wpilibj.Timer.delay(1); } }"),
 ("不寫 import，直接用 command2 完整名稱", "V2", "implements Mechanism", "class X extends org.wpilib.command2.SubsystemBase {}"),
 ("command2 萬用匯入", "V2", "移除這行", "import org.wpilib.command2.*;\nclass X {}"),
 ("漏寫 return（同檔另有錯誤）", "編譯", "修正這一行", "import org.wpilib.nothing.Foo;\nclass X { int a(){ } }"),
 ("runRepeatedly 裡忙等", "卡住", "waitUntil", mech("Command c(){ return runRepeatedly(() -> { while (!done()) {} }).named(\"x\"); }")),
 ("輔助方法裡忙等", "卡住", "waitUntil", mech("void waitDone(){ while (!done()) { setVoltage(3); } } Command c(){ return run(co -> { waitDone(); stop(); }).named(\"x\"); }")),
 ("用變數接感測器值的忙等", "卡住", "waitUntil", mech("void waitDone(){ boolean d; do { d = done(); } while (!d); }")),
 ("看時鐘忙等", "卡住", "waitUntil", mech("void pause(){ double t = Timer.getTimestamp() + 1; while (Timer.getTimestamp() < t) {} }")),
 ("for 有更新式但條件跟它無關", "迴圈", "yield", mech("Command c(){ return run(co -> { for (int i = 0; !done(); i++) { setVoltage(i); } stop(); }).named(\"x\"); }")),
 ("交給不會讓出的輔助方法", "迴圈", "yield", mech("void log(Coroutine co){ o++; } Command c(){ return run(co -> { do { log(co); } while (!done()); }).named(\"x\"); }")),
 ("協程裡把搖桿死數值傳進持續命令", "搖桿", "DoubleSupplier", mech("Command drive(double v){ return runRepeatedly(() -> setVoltage(v)).named(\"d\"); }\n static Command c(X x, CommandGamepad g){ return Command.noRequirements(co -> { co.await(x.drive(-g.getLeftY())); }).named(\"x\"); }")),
 ("搖桿值先存變數", "搖桿", "DoubleSupplier", mech("Command drive(double v){ return runRepeatedly(() -> setVoltage(v)).named(\"d\"); }\n void bind(CommandGamepad g){ double y = -g.getLeftY(); setDefaultCommand(drive(y)); }")),
 ("搖桿值先存變數再給 lambda", "搖桿", "lambda", mech("Command drive(CommandGamepad g){ double y = -g.getLeftY(); return runRepeatedly(() -> setVoltage(y)).named(\"d\"); }")),
 ("經過包裝類別共用 CAN ID", "重複編號", "核對", M + "class Mo { Mo(org.wpilib.hardware.bus.CANPort p, int id){ new " + SPARK + "(p, id, null); } }\nclass Y { Mo a = new Mo(org.wpilib.hardware.bus.CANPort.CAN_S0, 4); Mo b = new Mo(org.wpilib.hardware.bus.CANPort.CAN_S0, 4); }"),
 ("常數寫成一樣的 PWM 腳位", "重複編號", "核對", M + "class Y { static final int L = 3, R = 3; " + PWM + " a = new " + PWM + "(L); " + PWM + " b = new " + PWM + "(R); }"),
 ("建構子才指定的命令欄位永不結束", "await", "fork", mech("final Command k; X(int q){ k = halt(); } Command c(){ return Command.noRequirements(co -> { co.await(k); o++; }).named(\"x\"); }").replace("X(){}", "")),
 ("方法參考當命令本體，永不結束", "await", "fork", mech("void body(Coroutine co){ while (true) { co.yield(); } } Command b(){ return run(this::body).named(\"b\"); } Command c(){ return Command.noRequirements(co -> { co.await(b()); o++; }).named(\"x\"); }")),
 ("區域變數 fork 後立刻搶同機構", "搶機構", "waitUntil", mech("Command once(){ return run(co -> stop()).named(\"o\"); }\n static Command c(X x){ var a = x.halt(); var b = x.once(); return Command.noRequirements(co -> { co.fork(a);\n co.await(b); }).named(\"x\"); }")),
 ("fork 後又搶流程裡的機構", "搶機構", "取消", mech("static Command flow(X x){ return Command.noRequirements(co -> { co.await(x.halt()); }).named(\"f\"); }\n static Command c(X x){ return Command.noRequirements(co -> { co.fork(x.halt());\n co.await(flow(x)); }).named(\"x\"); }")),
 ("別名指向同一機構", "搶機構", "例外", mech("Command once(){ return run(co -> stop()).named(\"o\"); }") + "\nclass R { X fly = new X(); Command c(){ var f = fly; return Command.noRequirements(co -> { co.awaitAll(fly.once(), f.halt()); }).named(\"x\"); } }"),
 ("parallel 同機構", "搶機構", "例外", mech("Command c(){ return Command.parallel(halt(), idle()).named(\"x\"); }")),
 ("awaitAny(List.of) 同機構", "搶機構", "例外", mech("static Command c(X x){ return Command.noRequirements(co -> { co.awaitAny(java.util.List.of(x.halt(), x.idle())); }).named(\"x\"); }")),
 ("機構方法用 noRequirements 直接輸出", "沒占用", "run(...)", motor("Command c(){ return Command.noRequirements(co -> { setVoltage(5); co.wait(Seconds.of(1)); stop(); }).named(\"x\"); }")),
 ("流程直接操作機構", "沒占用", "await", motor("static Command c(X x){ return Command.noRequirements(co -> { x.setVoltage(5); co.wait(Seconds.of(1)); x.stop(); }).named(\"x\"); }")),
 ("預設指令沒有占用機構", "預設指令", "例外", mech("X(int q){ setDefaultCommand(Command.noRequirements(co -> co.park()).named(\"p\")); }")),
 ("預設指令是別的機構的命令", "預設指令", "例外", mech("") + "\nclass R { X a = new X(); X b = new X(){}; R(){ a.setDefaultCommand(b.halt()); } }"),
 ("預設指令會讓馬達轉", "預設指令", "一直動", mech("X(int q){ setDefaultCommand(runRepeatedly(() -> setVoltage(4)).named(\"d\")); }")),
 ("同一按鍵綁兩個同機構命令", "搶機構", "onFalse", mech("Command spin(){ return runRepeatedly(() -> setVoltage(4)).named(\"s\"); }") + "\nclass T { T(CommandGamepad g, X x){ g.faceDown().whileTrue(x.spin()); g.faceDown().whileTrue(x.halt()); } }"),
 ("中途 return 沒停馬達", "收尾", "return 前", mech("Command c(){ return run(co -> { setVoltage(5); if (co.waitUntil(this::done, Seconds.of(1)).timedOut()) { return; } stop(); }).whenCanceled(this::stop).named(\"x\"); }")),
 ("whenCanceled 反而啟動馬達", "收尾", "停止", mech("Command c(){ return run(co -> { setVoltage(5); co.park(); }).whenCanceled(() -> setVoltage(5)).named(\"x\"); }")),
 ("註解寫 unbind 不能關掉綁定檢查", "重複綁定", "CommandOpMode", mech("") + "\nclass T implements org.wpilib.opmode.OpMode { String unbind = \"unbind\"; /* unbind */ T(CommandGamepad g, X x){ g.faceDown().onTrue(x.halt()); } }"),
 ("舊版 CommandOpMode 沒擋停用", "停用", "新的 CommandOpMode", mech("") + "\n" + OP_OLD + "class T extends CommandOpMode { T(CommandGamepad g, X x){ on(g.faceDown()).onTrue(x.halt()); } }"),
 ("登記了卻綁在原本的按鍵上", "重複綁定", "on(按鍵)", opm("class T extends CommandOpMode { T(CommandGamepad g, X x){ Trigger t = g.faceDown(); on(t); t.onTrue(x.halt()); } }")),
 ("停用後目標殘留", "停用", "followWhileDisabled", M + "interface Mo { void setPosition(double p); }\nclass X implements Mechanism { Mo m; double target = 0; X(){ setDefaultCommand(hold()); } Command hold(){ return runRepeatedly(() -> m.setPosition(target)).named(\"h\"); } Command to(double p){ return run(co -> { target = p; co.wait(Seconds.of(1)); }).named(\"t\"); } }"),
 ("必改不能用沒寫規則名的 v3ok 蓋掉", "迴圈", "豁免無效", mech("Command c(){ return run(co -> {\n // v3ok: 我確定沒問題\n do { o++; } while(!done());\n }).named(\"x\"); }")),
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
 ("await raceWith 有一邊會結束", mech("Command s(){ return run(co -> stop()).named(\"s\"); } Command c(){ return Command.noRequirements(co -> { co.await(halt().raceWith(Command.waitFor(Seconds.of(1)).named(\"w\")).named(\"r\")); System.out.println(1); }).named(\"x\"); }")),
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
 ("CommandOpMode 正確使用 on 與其他條件", opm("class T extends CommandOpMode { T(CommandGamepad g, X x){ on(g.faceDown()).debounce(Seconds.of(0.2)).onTrue(x.halt()).onFalse(x.halt()); on(g.faceUp()).and(on(g.start())).onTrue(x.halt()); } @Override public void close(){ super.close(); } }")),
 ("CommandOpMode 先存變數再綁定", opm("class T extends CommandOpMode { T(CommandGamepad g, X x){ Trigger t = on(g.faceDown()); t.onTrue(x.halt()); } }")),
 ("Mechanism 的 periodic 有手動呼叫", mech("public void periodic(){ o++; }") + "\nclass R extends org.wpilib.framework.OpModeRobot { X x = new X(); @Override public void robotPeriodic(){ Scheduler.getDefault().run(); x.periodic(); } }"),
 ("帶標籤 break outer 不誤報卡死", mech("Command c(){ return run(co -> { outer: for(;;) { while(true) { if (done()) break outer; co.yield(); } } }).named(\"x\"); }")),
 ("if 提前 return 不誤報搶機構", mech("Command ready(){ return run(co -> { while(!done()) co.yield(); }).named(\"r\"); }\n static Command c(X x, boolean f){ return Command.noRequirements(co -> { if (f) { co.fork(x.halt()); return; } co.await(x.ready()); }).named(\"x\"); }")),
 ("背景執行緒 extends Thread 允許 sleep", M + "class Bg extends Thread { @Override public void run(){ try { Thread.sleep(10); } catch (InterruptedException e) {} } }"),
 ("背景執行緒 lambda 允許 sleep", M + "class X { Thread t = new Thread(() -> { try { Thread.sleep(10); } catch (InterruptedException e) {} }); }"),
 ("switch 互斥分支各自建立同一機構", M + "class X implements Mechanism {} class Y { X a; Y(int m){ switch(m){ case 0: a = new X(); break; default: a = new X(); break; } } }"),
 ("if/else 互斥分支各自建立同一機構", M + "class X implements Mechanism {} class Y { X a; Y(boolean r){ if (r) { a = new X(); } else { a = new X(); } } }"),
 ("waitUntil 帶逾時正確放行", mech("Command c(){ return run(co -> { co.waitUntil(this::done, Seconds.of(1)); }).named(\"x\"); }")),
 # --- 12/29 聯合審查指出的誤報
 ("外圈靠固定次數的內圈讓出", mech("Command c(){ return run(co -> { while (true) { for (int i = 0; i < 25; i++) co.yield(); } }).named(\"x\"); }")),
 ("上層類別已設預設指令", mech("X(int q){ setDefaultCommand(halt()); }") + "\nclass Y extends X { Y(){ super(1); } Command c(){ return run(co -> { setVoltage(5); co.wait(Seconds.of(1)); }).whenCanceled(this::stop).named(\"y\"); } }"),
 ("收尾方法名稱不同但都會停", mech("void stopAll(){ stop(); } Command c(){ return run(co -> { setVoltage(5); co.wait(Seconds.of(1)); stopAll(); }).whenCanceled(this::stop).named(\"x\"); }")),
 ("排程執行緒允許 sleep", M + "class X { void a(java.util.concurrent.ScheduledExecutorService e){ e.schedule(() -> { try { Thread.sleep(10); } catch (InterruptedException x) {} }, 1, java.util.concurrent.TimeUnit.SECONDS); } }"),
 ("中間等過之後換動作", mech("Command up(){ return runRepeatedly(() -> setVoltage(2)).named(\"u\"); }\n static Command c(X x){ return Command.noRequirements(co -> { co.fork(x.up()); co.wait(Seconds.of(1)); co.fork(x.halt()); co.wait(Seconds.of(1)); }).named(\"x\"); }")),
 ("一般計算迴圈", M + "class X { double wrap(double a){ while (a > Math.PI) a -= 2 * Math.PI; return a; } int sum(java.util.Iterator<Integer> it){ int s = 0; while (it.hasNext()) s += it.next(); return s; } int n(java.util.Queue<Integer> q){ int c = 0; while (!q.isEmpty()) { q.poll(); c++; } return c; } void read(java.io.BufferedReader r) throws java.io.IOException { String l; while ((l = r.readLine()) != null) { System.out.println(l); } } }"),
 ("協程裡的純計算 do-while", mech("Command c(){ return run(co -> { int i = 0; do { i++; } while (i < 10); setVoltage(i); stop(); }).named(\"x\"); }")),
 ("背景執行緒的無窮迴圈", M + "class X { Thread t = new Thread(() -> { while (true) { try { Thread.sleep(20); } catch (InterruptedException e) { return; } } }); }"),
 ("腳位相同但種類不同", M + "class Y { " + PWM + " a = new " + PWM + "(3); org.wpilib.hardware.discrete.DigitalInput d = new org.wpilib.hardware.discrete.DigitalInput(3); }"),
 ("兩台機器人用 if/else 選不同設定", M + "class Y { " + PWM + " a; Y(boolean r){ if (r) { a = new " + PWM + "(3); } else { a = new " + PWM + "(3); } } }"),
 ("同一按鍵不同機構、放開另外綁", mech("") + "\nclass T { T(CommandGamepad g, X a, X b){ g.faceDown().whileTrue(a.halt()); g.faceDown().whileTrue(b.halt()); g.faceDown().onFalse(a.halt()); } }"),
 ("占用上層機構再操作子機構", M + "class In implements Mechanism { " + PWM + " m; In(){ setDefaultCommand(runRepeatedly(() -> m.setThrottle(0)).named(\"s\")); } void go(){ m.setThrottle(1); } }\nclass Super implements Mechanism { final In in = new In(); Command c(){ return run(co -> { in.go(); co.park(); }).named(\"c\"); } }"),
 ("requiring 明確占用後直接操作", M + "class In implements Mechanism { " + PWM + " m; In(){ setDefaultCommand(runRepeatedly(() -> m.setThrottle(0)).named(\"s\")); } void go(){ m.setThrottle(1); }\n static Command c(In a, In b){ return Command.requiring(a, b).executing(co -> { a.go(); b.go(); co.park(); }).named(\"c\"); } }"),
 ("搖桿在協程迴圈裡每圈重讀", mech("Command c(CommandGamepad g){ return run(co -> { while (true) { double y = -g.getLeftY(); setVoltage(y); co.yield(); } }).named(\"x\"); }")),
 ("寫明規則與理由的豁免", mech("Command c(){ return Command.noRequirements(co -> { co.fork(halt());\n co.await(idleFor(Seconds.of(1))); // v3ok:[搶機構] 測試用，刻意取代\n }).named(\"x\"); }")),
]


# 這幾題的問題只存在於 Alpha 7，新版官方已修好或有新方法
ALPHA7_ONLY = {"Alpha 8 的 whenExited", "ForkResult.awaitCompletion 缺陷", "Alpha 7 把組合條件放進 on(...)，換模式後失效"}


def run_all(codes):
    """一次把全部題目交給檢查器，回傳每題的報告。"""
    root = pathlib.Path(tempfile.mkdtemp())
    try:
        for i, code in enumerate(codes):
            f = root / f"{i:04d}" / "src/main/java/first/robot/X.java"
            f.parent.mkdir(parents=True)
            f.write_text(code if code.startswith("package") else "package first.robot;\n" + code, encoding="utf-8")
        r = subprocess.run([JAVA, "-jar", str(JAR), "--many", str(root), *EXTRA], capture_output=True, text=True, encoding="utf-8")
        parts = re.split(r"(?m)^=== \d{4}\n", r.stdout)[1:]
        assert len(parts) == len(codes), r.stdout[-2000:] + r.stderr[-2000:]
        return parts
    finally:
        shutil.rmtree(root, ignore_errors=True)


def items(out):
    return re.findall(r"- \[(.+?)\] .*?\n  問題：(.*)\n  改法：(.*)", out)


def main(version="2027.0.0-alpha-7"):
    EXTRA[:] = ["--wpilib", version]
    questions = [c for c in BAD if "alpha-7" in version or c[0] not in ALPHA7_ONLY]
    reports = run_all([c[-1] for c in questions] + [c[-1] for c in GOOD])
    bad = good = 0
    for (name, rule, want, _), out in zip(questions, reports):
        found = items(out)
        ok = any(r == rule and want in p + f for r, p, f in found)
        extra = sorted({r for r, _, _ in found if r != rule})
        bad += ok
        print("檢出" if ok else "漏掉", name, "" if ok else "\n" + out, ("  另報：" + "、".join(extra)) if ok and extra else "")
    for (name, _), out in zip(GOOD, reports[len(questions):]):
        ok = "必改 0、請確認 0、" in out and all(r == "逾時" for r, _, _ in items(out))  # 沒寫逾時只是提醒，不算錯
        good += ok
        print("正確放行" if ok else "誤報", name, "" if ok else "\n" + out)
    print(f"\n{version}：錯誤題檢出 {bad}/{len(questions)}，正確題放行 {good}/{len(GOOD)}")
    return bad == len(questions) and good == len(GOOD)


if __name__ == "__main__":
    kits = sorted(p.name[7:-8] for p in (JAR.parent / "lib").glob("wpilib-*-api.jar"))
    sys.exit(not all([main(v) for v in (sys.argv[1:] or kits)]))
