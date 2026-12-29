package first.robot.mechanisms;

import static org.wpilib.units.Units.Seconds;

import first.robot.hardware.Motor;
import java.util.function.BooleanSupplier;
import org.wpilib.command3.Command;
import org.wpilib.command3.Coroutine;
import org.wpilib.command3.Mechanism;
import org.wpilib.command3.Scheduler;

/**
 * 會受重力影響的手臂。示範：動作結束後要繼續「維持位置」，不是停馬達。
 *
 * <p>注意：馬達位置以轉數計，開機時的位置視為 0。沒有絕對編碼器時，開機前手臂一定要先放在收起位置，否則所有行程都會偏移。
 * 第一次上機前，先量好實際行程，並在馬達控制器設定軟限位（見 Robot.java）。
 */
public class Arm implements Mechanism {
  public static final double STOWED = 0.0;
  public static final double DOWN = 12.0;
  private static final double TOLERANCE = 0.3;

  private final Motor motor;
  private final BooleanSupplier disabled;
  private double target = Double.NaN; // NaN 代表還不知道目前位置，這時不輸出

  /**
   * @param disabled 機器人是否停用中，傳 RobotState::isDisabled
   */
  public Arm(Motor motor, BooleanSupplier disabled) {
    this.motor = motor;
    this.disabled = disabled;
    setDefaultCommand(hold());
    Scheduler.getDefault().addPeriodic(this::followWhileDisabled);
  }

  /** 停用時手臂可能被人推動或自己掉下來。讓目標跟著目前位置，重新啟用時才不會突然衝回舊目標。 */
  private void followWhileDisabled() {
    double position = motor.getPosition();
    if ((disabled.getAsBoolean() || Double.isNaN(target)) && Double.isFinite(position)) {
      target = position;
    }
  }

  /** 預設指令：維持在最後一次的目標位置，避免手臂掉下來。 */
  public Command hold() {
    return runRepeatedly(this::holdPosition)
        .withPriority(Command.LOWEST_PRIORITY)
        .named("Arm.Hold");
  }

  private void holdPosition() {
    if (Double.isNaN(target)) {
      motor.stop();
    } else {
      motor.setPosition(target);
    }
  }

  /** 移動到指定位置，到位或超過 2 秒就結束，之後由 hold() 接手維持。要接著做別的事時，先用 isAtTarget() 確認。 */
  public Command moveTo(double rotations) {
    return run(coroutine -> {
          target = Math.clamp(rotations, Math.min(STOWED, DOWN), Math.max(STOWED, DOWN));
          motor.setPosition(target);
          Coroutine.WaitResult result = coroutine.waitUntil(this::isAtTarget, Seconds.of(2.0));
          if (result.timedOut()) {
            System.err.println("手臂 2 秒內沒有到位，目標 " + target + "，目前 " + motor.getPosition());
          }
        })
        .named("Arm.MoveTo");
  }

  public boolean isAtTarget() {
    return Math.abs(motor.getPosition() - target) < TOLERANCE;
  }
}
