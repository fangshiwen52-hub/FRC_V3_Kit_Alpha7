package first.robot.routines;

import static org.wpilib.units.Units.Seconds;

import first.robot.mechanisms.Arm;
import first.robot.mechanisms.Flywheel;
import first.robot.mechanisms.Roller;
import org.wpilib.command3.Command;

/** 跨機構流程。示範 fork、await、waitUntil 的分工。 */
public final class ScoreRoutines {
  private static final double SHOOT_RPS = 60.0;
  private static final double FEED_VOLTS = 6.0;
  private static final double INTAKE_VOLTS = 8.0;

  private ScoreRoutines() {}

  /** 飛輪加速 → 到速才送料 → 結束後飛輪自動停。 */
  public static Command shoot(Flywheel flywheel, Roller feeder) {
    return Command.noRequirements(
            coroutine -> {
              // 1. 持續動作放背景。這個流程結束時會自動被取消，飛輪跟著停。
              coroutine.fork(flywheel.spinAt(SHOOT_RPS));

              // 2. 用「查詢方法」等到速。不要另外寫一個占用飛輪的等待命令，會把上面的加速取消掉。
              var result =
                  coroutine.waitUntil(() -> flywheel.isAtSpeed(SHOOT_RPS), Seconds.of(1.5));
              if (result.timedOut()) {
                System.err.println("飛輪 1.5 秒內沒有到速，取消射擊");
                return;
              }

              // 3. 會自己結束的動作才用 await。
              coroutine.await(feeder.spinFor(FEED_VOLTS, Seconds.of(0.5)));
            })
        .named("Shoot");
  }

  /** 按住吸球：手臂放下，確定到位後滾輪才持續轉，放開按鍵滾輪就停，手臂停在放下的位置。 */
  public static Command intake(Arm arm, Roller roller) {
    return Command.noRequirements(
            coroutine -> {
              coroutine.await(arm.moveTo(Arm.DOWN));
              if (!arm.isAtTarget()) {
                System.err.println("手臂沒有放到位，不啟動滾輪");
                return;
              }
              coroutine.fork(roller.spin(INTAKE_VOLTS));
              coroutine.park(); // 一直停在這裡，直到被取消；後面不能再寫程式
            })
        .named("Intake");
  }
}
