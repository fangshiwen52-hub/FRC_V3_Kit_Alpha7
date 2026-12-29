package org.wpilib.command3;

import static org.wpilib.units.Units.Seconds;

import first.robot.hardware.Motor;
import first.robot.mechanisms.*;
import first.robot.opmodes.CommandOpMode;
import first.robot.routines.ScoreRoutines;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.wpilib.system.RobotController;

/**
 * 範本程式的官方排程器行為測試（不需實體硬體或 HAL）。同一份測試會用工具包內附的每個 WPILib 版本各跑一次。
 *
 * <p>檔案用途：實際以官方 {@link Scheduler} 搭配模擬馬達（SimMotor）和虛擬時鐘，
 * 逐週期（每 20ms 一圈）驗證 {@code project/.frc-v3/templates} 裡所有機構、跨機構流程與 OpMode 的執行行為，
 * 包含正常操作、飛輪／手臂卡住逾時、感測器斷線、停用時誤觸按鍵、按著按鍵啟用、停用時機構被推動、重複啟用與切換模式。
 *
 * <p>為什麼套件名稱是 {@code org.wpilib.command3}：為了替換同套件的 Driver Station 讀取類別（{@link FakeRobot}），
 * 模擬切換 OpMode 與停用，讓測試完全不依賴機器人底層 HAL。
 *
 * <p>執行方式：在工具包根目錄執行 {@code python maintainer/build.py --test}。
 */
public class TemplateBehavior {
  static long now = 0;
  static int failed = 0, count = 0;

  static class SimMotor implements Motor {
    double volts, velocity, position, target; int kind; boolean stuck;
    public void setVoltage(double v) { kind = 1; volts = v; }
    public void setVelocity(double r) { kind = 2; target = r; }
    public void setPosition(double r) { kind = 3; target = r; }
    public void stop() { kind = 0; }
    public double getVelocity() { return velocity; }
    public double getPosition() { return position; }
    boolean driving() { return kind == 1 && volts != 0 || kind == 2 && target != 0; }
    void step() {
      double goal = kind == 1 ? volts * 8 : kind == 2 ? target : 0;
      if (kind == 3) { if (!stuck) position += Math.clamp(target - position, -0.4, 0.4); return; }
      if (!stuck) velocity += (goal - velocity) * 0.15;
      position += velocity * 0.02;
    }
  }

  static SimMotor l = new SimMotor(), r = new SimMotor(), fly = new SimMotor(), feed = new SimMotor(), in = new SimMotor(), arm = new SimMotor();
  static SimMotor[] all = {l, r, fly, feed, in, arm};
  static Scheduler s = Scheduler.getDefault();

  static void tick(int n) { for (int i = 0; i < n; i++) { s.run(); for (var m : all) m.step(); now += 20_000_000L; } }
  static void check(String name, boolean ok) { count++; if (!ok) failed++; System.out.println((ok ? "通過  " : "失敗  ") + name); }

  public static void main(String[] a) {
    System.setOut(new PrintStream(System.out, true, StandardCharsets.UTF_8));
    System.setErr(new PrintStream(System.err, true, StandardCharsets.UTF_8));
    FakeRobot.install();
    RobotController.setTimeSource(() -> now);
    var drive = new Drive(l, r); var flywheel = new Flywheel(fly); var feeder = new Roller("Feeder", feed);
    var intake = new Roller("Intake", in); var armM = new Arm(arm, () -> !FakeRobot.enabled);
    tick(3);
    check("開機後沒有任何馬達在轉", !l.driving() && !fly.driving() && !feed.driving() && !in.driving());

    s.schedule(drive.driveFor(3, Seconds.of(0.5))); tick(10); boolean mid = l.driving() && r.driving(); tick(40);
    check("定時前進：中途有動、時間到自動停", mid && !l.driving() && !r.driving());
    var d = drive.driveFor(3, Seconds.of(5)); s.schedule(d); tick(5); s.cancel(d); check("定時前進：被取消時立刻停", !l.driving()); tick(2);
    double[] stick = {0.05}; var t = drive.tankDrive(() -> stick[0], () -> stick[0]); s.schedule(t); tick(2); boolean dead = l.volts == 0; stick[0] = 5; tick(2);
    check("搖桿死區有效，超出範圍會限制在 6V", dead && l.volts == 6.0); s.cancel(t); tick(2);

    s.schedule(feeder.spinFor(6, Seconds.of(0.2))); tick(5); mid = feed.driving(); tick(20); check("滾輪定時動作：自然結束後停止", mid && !feed.driving());

    var shot = ScoreRoutines.shoot(flywheel, feeder); s.schedule(shot);
    boolean early = false, fed = false; double feedSpeed = 0;
    for (int i = 0; i < 150; i++) { tick(1); if (feed.driving()) { fed = true; if (feedSpeed == 0) feedSpeed = fly.velocity; if (fly.velocity < 57) early = true; } }
    check("射擊：到速後才送料（開始送料時 " + Math.round(feedSpeed) + " 轉/秒）", fed && !early);
    check("射擊：結束後飛輪與送料都停、流程已結束", !fly.driving() && !feed.driving() && !s.isRunning(shot));

    fly.stuck = true; fly.velocity = 0; shot = ScoreRoutines.shoot(flywheel, feeder); s.schedule(shot); fed = false;
    for (int i = 0; i < 100; i++) { tick(1); fed |= feed.driving(); }
    check("射擊：飛輪卡住時逾時退出，沒有送料、飛輪停止", !fed && !fly.driving() && !s.isRunning(shot)); fly.stuck = false;

    var ic = ScoreRoutines.intake(armM, intake); s.schedule(ic); tick(3); boolean notYet = !in.driving(); tick(60); boolean on = in.driving(); s.cancel(ic); tick(3);
    check("吸球：手臂到位後滾輪才轉，放開就停", notYet && on && !in.driving());
    check("吸球：放開後手臂維持在放下位置", Math.abs(arm.position - Arm.DOWN) < 0.3 && arm.kind == 3);
    s.schedule(armM.moveTo(Arm.STOWED)); tick(60); check("手臂：收回並持續維持位置", Math.abs(arm.position) < 0.3 && arm.kind == 3);
    arm.stuck = true; var mv = armM.moveTo(Arm.DOWN); s.schedule(mv); tick(120); check("手臂：卡住時 2 秒後結束，不會卡死流程", !s.isRunning(mv)); arm.stuck = false; s.schedule(armM.moveTo(Arm.STOWED)); tick(60);

    // ---- 手臂沒到位、感測器斷線
    arm.stuck = true; ic = ScoreRoutines.intake(armM, intake); s.schedule(ic); boolean spun = false;
    for (int i = 0; i < 150; i++) { tick(1); spun |= in.driving(); }
    check("吸球：手臂卡住沒到位時，滾輪不會轉", !spun && !s.isRunning(ic)); arm.stuck = false; s.schedule(armM.moveTo(Arm.STOWED)); tick(60);
    var lost = new SimMotor() { public double getPosition() { return Double.NaN; } }; var lostArm = new Arm(lost, () -> false); tick(5);
    check("手臂：讀不到位置時不輸出，也不會誤判到位", lost.kind == 0 && !lostArm.isAtTarget());

    // ---- OpMode 與停用
    boolean[] btn = {false}; int[] beep = {0}, let = {0}, combo = {0};
    // 官方 CommandGamepad 會把同一個按鍵物件快取起來重複使用，這裡照做
    Trigger[] cache = {null};
    class Tele extends CommandOpMode { Tele() {
      if (cache[0] == null) cache[0] = new Trigger(() -> btn[0]);
      var button = cache[0];
      setDefaultCommand(drive, drive.tankDrive(() -> 1.0, () -> 1.0));
      on(button).toggleOnTrue(intake.spin(5));
      on(button).onTrue(Command.noRequirements(co -> beep[0]++).named("beep"));
      on(button).onFalse(Command.noRequirements(co -> let[0]++).named("release"));
      on(button).and(() -> true).onTrue(Command.noRequirements(co -> combo[0]++).named("combo")); }
      @Override protected boolean isRobotEnabled() { return FakeRobot.enabled; } }
    class Auto extends CommandOpMode { @Override protected boolean isRobotEnabled() { return FakeRobot.enabled; } }

    FakeRobot.enabled = false; FakeRobot.mode = 7; CommandOpMode op = new Tele(); tick(3);
    btn[0] = true; tick(3); btn[0] = false; tick(3);
    check("停用時按按鍵：完全沒有反應", beep[0] == 0 && let[0] == 0 && !in.driving());
    FakeRobot.enabled = true; tick(5);
    check("停用時按過按鍵再啟用：機構不會自己動", beep[0] == 0 && !in.driving());
    check("啟用那一刻不會誤觸 onFalse", let[0] == 0);
    op.close(); FakeRobot.enabled = false; op = new Tele(); btn[0] = true; tick(5); FakeRobot.enabled = true; tick(5);
    boolean held = beep[0] == 0 && !in.driving(); btn[0] = false; tick(3); btn[0] = true; tick(3); btn[0] = false; tick(3);
    check("按著按鍵啟用：不會觸發，放開再按才算數", held && beep[0] == 1 && in.driving());
    op.close(); FakeRobot.enabled = false; tick(2);
    check("停用時，切換開關類的命令會被取消", !in.driving());
    op = new Tele(); FakeRobot.enabled = true; tick(5); check("重新啟用後，之前的切換命令不會復活", !in.driving());

    s.schedule(armM.moveTo(Arm.DOWN)); tick(60); FakeRobot.enabled = false; op.close(); tick(3);
    arm.kind = 0; arm.position = 2.0; tick(3); double before = arm.position; FakeRobot.enabled = true; tick(20);
    check("停用時手臂被推走，重新啟用不會衝回舊目標（移動 " + Math.round(Math.abs(arm.position - before) * 100) / 100.0 + " 轉）", Math.abs(arm.position - before) < 0.3);

    beep[0] = 0; op = new Tele(); tick(2); String seq = "";
    boolean teleDriveOn = l.driving() && r.driving();
    for (int round = 0; round < 3; round++) { for (int i = 0; i < 2; i++) { btn[0] = true; tick(3); btn[0] = false; tick(3); seq += in.driving() ? "1" : "0"; } op.close(); op = new Tele(); tick(2); }
    check("OpMode 停用再啟用 3 次：切換鍵仍正常（" + seq + "），每按一次只觸發一次（" + beep[0] + "/6）", seq.equals("101010") && beep[0] == 6);
    btn[0] = true; tick(3); btn[0] = false; tick(1); op.close(); tick(2); check("OpMode 關閉時，執行中的命令會被取消", !in.driving());
    check("OpMode 關閉時，底盤預設指令自動還原為停止", teleDriveOn && !l.driving() && !r.driving());

    FakeRobot.mode = 8; op = new Auto(); tick(5); boolean autoQuiet = !l.driving() && !in.driving(); op.close();
    beep[0] = 0; combo[0] = 0; FakeRobot.mode = 7; op = new Tele(); tick(3); btn[0] = true; tick(3); btn[0] = false; tick(3);
    check("手動→自動→手動：自動模式沒有殘留，回來後按鍵仍然有效（" + beep[0] + "、組合條件 " + combo[0] + "）", autoQuiet && beep[0] == 1 && combo[0] == 1);
    int[] global = {0}; op.close(); FakeRobot.mode = 0; var g = new Trigger(() -> btn[0]); g.onTrue(Command.noRequirements(co -> global[0]++).named("global"));
    FakeRobot.mode = 7; op = new Tele(); tick(2); op.close(); tick(1); btn[0] = true; tick(2); btn[0] = false; tick(2);
    check("OpMode 關閉後，Robot 裡的全域按鍵仍然有效", global[0] == 1);

    System.out.println("\n" + (count - failed) + "/" + count + " 通過"); System.exit(failed == 0 ? 0 : 1);
  }
}
