package first.robot.mechanisms;

import first.robot.hardware.Motor;
import org.wpilib.command3.Command;
import org.wpilib.command3.Mechanism;

/** 飛輪。示範：「是否到速」是查詢方法，不是命令，這樣才不會跟轉動中的命令搶機構。 */
public class Flywheel implements Mechanism {
  private static final double TOLERANCE_RPS = 2.0;

  private final Motor motor;

  public Flywheel(Motor motor) {
    this.motor = motor;
    setDefaultCommand(stop());
  }

  public Command stop() {
    return runRepeatedly(motor::stop)
        .withPriority(Command.LOWEST_PRIORITY)
        .named("Flywheel.Stop");
  }

  /** 維持轉速，不會自己結束。流程中用 fork，不要 await。 */
  public Command spinAt(double rotationsPerSecond) {
    return runRepeatedly(() -> motor.setVelocity(rotationsPerSecond))
        .whenCanceled(motor::stop)
        .named("Flywheel.SpinAt");
  }

  /** 給 waitUntil 或 Trigger 使用。不要寫成占用飛輪的命令。 */
  public boolean isAtSpeed(double rotationsPerSecond) {
    return Math.abs(motor.getVelocity() - rotationsPerSecond) < TOLERANCE_RPS;
  }
}
