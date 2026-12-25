package first.robot.mechanisms;

import first.robot.hardware.Motor;
import java.util.function.DoubleSupplier;
import org.wpilib.command3.Command;
import org.wpilib.command3.Mechanism;
import org.wpilib.units.measure.Time;

/** 坦克式底盤。示範：把搖桿值用 DoubleSupplier 傳進來，機構本身不認得手把。 */
public class Drive implements Mechanism {
  private static final double MAX_VOLTS = 6.0; // 第一次測試先用一半
  private static final double DEADBAND = 0.08;

  private final Motor left;
  private final Motor right;

  public Drive(Motor left, Motor right) {
    this.left = left;
    this.right = right;
    setDefaultCommand(stop());
  }

  /** 停止。官方內建的 idle() 只會占住機構，不會停馬達，所以每個機構都要自己寫這個。 */
  public Command stop() {
    return runRepeatedly(this::stopMotors)
        .withPriority(Command.LOWEST_PRIORITY)
        .named("Drive.Stop");
  }

  /** 手把駕駛。輸入範圍 -1～1，往前為正（搖桿 Y 軸往前是負的，呼叫時要先加負號）。 */
  public Command tankDrive(DoubleSupplier leftInput, DoubleSupplier rightInput) {
    return runRepeatedly(
            () ->
                setVolts(
                    shape(leftInput.getAsDouble()) * MAX_VOLTS,
                    shape(rightInput.getAsDouble()) * MAX_VOLTS))
        .whenCanceled(this::stopMotors)
        .named("Drive.TankDrive");
  }

  /** 以固定電壓開一段時間。會自己結束，所以本體最後要停，被取消時也要停。 */
  public Command driveFor(double volts, Time duration) {
    return run(coroutine -> {
          setVolts(volts, volts);
          coroutine.wait(duration);
          stopMotors();
        })
        .whenCanceled(this::stopMotors)
        .named("Drive.DriveFor");
  }

  private static double shape(double input) {
    double limited = Math.clamp(input, -1.0, 1.0);
    return Math.abs(limited) < DEADBAND ? 0.0 : limited;
  }

  private void setVolts(double leftVolts, double rightVolts) {
    left.setVoltage(leftVolts);
    right.setVoltage(rightVolts);
  }

  private void stopMotors() {
    left.stop();
    right.stop();
  }
}
