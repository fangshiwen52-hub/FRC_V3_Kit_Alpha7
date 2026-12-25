package first.robot.mechanisms;

import static org.wpilib.units.Units.Seconds;

import first.robot.hardware.Motor;
import org.wpilib.command3.Command;
import org.wpilib.command3.Coroutine;
import org.wpilib.command3.Mechanism;

/**
 * 會受重力影響的手臂。示範：動作結束後要繼續「維持位置」，不是停馬達。
 *
 * <p>注意：馬達位置以轉數計，開機時的位置視為 0。沒有絕對編碼器時，開機前手臂要先放在起始位置。
 */
public class Arm implements Mechanism {
  public static final double STOWED = 0.0;
  public static final double DOWN = 12.0;
  private static final double TOLERANCE = 0.3;

  private final Motor motor;
  private double target = STOWED;

  public Arm(Motor motor) {
    this.motor = motor;
    setDefaultCommand(hold());
  }

  /** 預設指令：維持在最後一次的目標位置，避免手臂掉下來。 */
  public Command hold() {
    return runRepeatedly(() -> motor.setPosition(target))
        .withPriority(Command.LOWEST_PRIORITY)
        .named("Arm.Hold");
  }

  /** 移動到指定位置，到位或超過 2 秒就結束，之後由 hold() 接手維持。 */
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
