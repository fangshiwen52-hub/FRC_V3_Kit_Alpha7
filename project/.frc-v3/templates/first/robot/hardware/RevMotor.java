package first.robot.hardware;

import com.revrobotics.PersistMode;
import com.revrobotics.REVLibError;
import com.revrobotics.ResetMode;
import com.revrobotics.spark.SparkLowLevel.ControlType;
import com.revrobotics.spark.SparkLowLevel.MotorType;
import com.revrobotics.spark.SparkMax;
import com.revrobotics.spark.config.SparkBaseConfig.IdleMode;
import com.revrobotics.spark.config.SparkMaxConfig;
import org.wpilib.hardware.bus.CANPort;

/**
 * SPARK MAX + NEO（REVLib 2027.0.0-alpha-7）。
 *
 * <p>跟 2026 不同：建構子第一個參數是 CANPort；讀取感測值回傳 Signal，要再呼叫 get(0.0)（避免剛開機尚未收到訊號時回傳 null）；
 * 單位換算設定已移除，轉速固定是「每分鐘轉數」，所以在這裡自己除以 60。
 * 飛輪等高速轉速控制建議額外設定前饋（config.closedLoop.feedForward），只靠 kP 會有穩態誤差。
 */
public final class RevMotor implements Motor {
  private final SparkMax motor;

  public RevMotor(
      CANPort port, int canId, boolean inverted, boolean brake, int currentLimitAmps, double kP) {
    motor = new SparkMax(port, canId, MotorType.kBrushless);

    var config = new SparkMaxConfig();
    config
        .inverted(inverted)
        .idleMode(brake ? IdleMode.kBrake : IdleMode.kCoast)
        .smartCurrentLimit(currentLimitAmps);
    config.closedLoop.pid(kP, 0.0, 0.0);

    REVLibError error =
        motor.configure(config, ResetMode.kResetSafeParameters, PersistMode.kPersistParameters);
    if (error != REVLibError.kOk) {
      System.err.println("SPARK MAX " + canId + " 設定失敗：" + error);
    }
  }

  @Override
  public void setVoltage(double volts) {
    motor.setVoltage(volts);
  }

  @Override
  public void setVelocity(double rotationsPerSecond) {
    motor.getClosedLoopController().setSetpoint(rotationsPerSecond * 60.0, ControlType.kVelocity);
  }

  @Override
  public void setPosition(double rotations) {
    motor.getClosedLoopController().setSetpoint(rotations, ControlType.kPosition);
  }

  @Override
  public void stop() {
    motor.stopMotor();
  }

  @Override
  public double getVelocity() {
    return motor.getEncoder().getVelocity().get(0.0) / 60.0;
  }

  @Override
  public double getPosition() {
    return motor.getEncoder().getPosition().get(0.0);
  }
}
