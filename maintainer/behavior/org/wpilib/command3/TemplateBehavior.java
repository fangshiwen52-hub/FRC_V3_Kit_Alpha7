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
 * 範本程式的官方排程器行為測試（不需實體硬體或 HAL）。
 *
 * <p>檔案用途：實際以 WPILib 2027 Alpha 7 官方 {@link Scheduler} 搭配模擬馬達（SimMotor）和虛擬時鐘，
 * 逐週期（每 20ms 一圈）驗證 {@code project/.frc-v3/templates} 裡所有機構、跨機構流程與 OpMode 的執行行為，
 * 包含正常操作、飛輪／手臂卡住逾時、OpMode 重複啟用與關閉時自動還原預設指令，共 15 項測試。
 *
 * <p>為什麼套件名稱是 {@code org.wpilib.command3}：為了呼叫同套件的 {@code OpModeFetcher.setFetcher(...)}
 * 模擬切換 OpMode，讓測試完全不依賴機器人底層 HAL。
 *
 * <p>執行方式：在工具包根目錄執行 {@code python maintainer/build.py --test}。
 */
public class TemplateBehavior {
  static long now = 0, mode = 0;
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
    OpModeFetcher.setFetcher(new OpModeFetcher() { long getOpModeId() { return mode; } String getOpModeName() { return "" + mode; } });
    RobotController.setTimeSource(() -> now);
    var drive = new Drive(l, r); var flywheel = new Flywheel(fly); var feeder = new Roller("Feeder", feed);
    var intake = new Roller("Intake", in); var armM = new Arm(arm);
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

    boolean[] btn = {false}; int[] beep = {0}; var button = new Trigger(() -> btn[0]);
    class Tele extends CommandOpMode { Tele() {
      setDefaultCommand(drive, drive.tankDrive(() -> 1.0, () -> 1.0));
      on(button).toggleOnTrue(intake.spin(5));
      on(button).onTrue(Command.noRequirements(co -> beep[0]++).named("beep")); } }
    mode = 7; var op = new Tele(); tick(2); String seq = "";
    boolean teleDriveOn = l.driving() && r.driving();
    for (int round = 0; round < 3; round++) { for (int i = 0; i < 2; i++) { btn[0] = true; tick(3); btn[0] = false; tick(3); seq += in.driving() ? "1" : "0"; } op.close(); op = new Tele(); tick(2); }
    check("OpMode 停用再啟用 3 次：切換鍵仍正常（" + seq + "），每按一次只觸發一次（" + beep[0] + "/6）", seq.equals("101010") && beep[0] == 6);
    btn[0] = true; tick(3); btn[0] = false; tick(1); op.close(); tick(2); check("OpMode 關閉時，執行中的命令會被取消", !in.driving());
    check("OpMode 關閉時，底盤預設指令自動還原為停止", teleDriveOn && !l.driving() && !r.driving());

    System.out.println("\n" + (count - failed) + "/" + count + " 通過"); System.exit(failed == 0 ? 0 : 1);
  }
}
