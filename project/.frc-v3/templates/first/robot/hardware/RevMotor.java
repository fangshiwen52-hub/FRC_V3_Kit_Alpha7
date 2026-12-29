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
 * <p>跟 2026 不同：建構子第一個參數是 CANPort；讀取感測值回傳 Signal，剛開機或斷線時沒有數值，要先看 isValid()；
 * 單位換算設定已移除，轉速固定是「每分鐘轉數」，所以在這裡自己除以 60。
 */
public final class RevMotor implements Motor {
  private final SparkMax motor;

  /**
   * @param kP 誤差 × kP＝輸出比例（-1～1）。轉速控制的誤差以每分鐘轉數計，位置控制以轉數計
   * @param kV 轉速前饋：每分鐘 1 轉需要幾伏特，約等於 12 ÷ 馬達空轉轉速（NEO 是 12 ÷ 5676 ≈ 0.0021）。只靠 kP 會追不到目標轉速；不做轉速控制填 0
   */
  public RevMotor(
      CANPort port,
      int canId,
      boolean inverted,
      boolean brake,
      int currentLimitAmps,
      double kP,
      double kV) {
    motor = new SparkMax(port, canId, MotorType.kBrushless);

    var config = new SparkMaxConfig();
    config
        .inverted(inverted)
        .idleMode(brake ? IdleMode.kBrake : IdleMode.kCoast)
        .smartCurrentLimit(currentLimitAmps);
    config.closedLoop.pid(kP, 0.0, 0.0);
    config.closedLoop.feedForward.kV(kV);

    REVLibError error =
        motor.configure(config, ResetMode.kResetSafeParameters, PersistMode.kPersistParameters);
    if (error != REVLibError.kOk) {
      System.err.println("SPARK MAX " + canId + " 設定失敗：" + error);
    }
  }

  /** 設定軟限位（單位：轉數），超出範圍時馬達控制器會自己停止往那個方向出力。 */
  public RevMotor withSoftLimits(double min, double max) {
    var config = new SparkMaxConfig();
    config
        .softLimit
        .reverseSoftLimit(min)
        .reverseSoftLimitEnabled(true)
        .forwardSoftLimit(max)
        .forwardSoftLimitEnabled(true);
    REVLibError error =
        motor.configure(config, ResetMode.kNoResetSafeParameters, PersistMode.kPersistParameters);
    if (error != REVLibError.kOk) {
      System.err.println("SPARK MAX " + motor.getDeviceId() + " 軟限位設定失敗：" + error);
    }
    return this;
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
    var signal = motor.getEncoder().getVelocity();
    return signal.isValid() ? signal.get(Double.NaN) / 60.0 : Double.NaN;
  }

  @Override
  public double getPosition() {
    var signal = motor.getEncoder().getPosition();
    return signal.isValid() ? signal.get(Double.NaN) : Double.NaN;
  }
}
