package first.robot.hardware;

import static org.wpilib.units.Units.Rotations;
import static org.wpilib.units.Units.RotationsPerSecond;

import com.ctre.phoenix6.CANBus;
import com.ctre.phoenix6.StatusCode;
import com.ctre.phoenix6.configs.TalonFXConfiguration;
import com.ctre.phoenix6.controls.NeutralOut;
import com.ctre.phoenix6.controls.PositionVoltage;
import com.ctre.phoenix6.controls.VelocityVoltage;
import com.ctre.phoenix6.controls.VoltageOut;
import com.ctre.phoenix6.hardware.TalonFX;
import com.ctre.phoenix6.signals.InvertedValue;
import com.ctre.phoenix6.signals.NeutralModeValue;

/**
 * TalonFX（Kraken／Falcon，Phoenix 6 26.70.0-alpha-2）。
 *
 * <p>只用免授權功能（VoltageOut、VelocityVoltage、PositionVoltage），不需要 Phoenix Pro。
 *
 * <p>CANBus 的寫法：接 CANivore 用 new CANBus("名稱")；接 Systemcore 內建埠用 new CANBus(CANPort.CAN_S0)。
 */
public final class CtreMotor implements Motor {
  private final TalonFX motor;
  private final VoltageOut voltageRequest = new VoltageOut(0);
  private final VelocityVoltage velocityRequest = new VelocityVoltage(0).withSlot(0);
  private final PositionVoltage positionRequest = new PositionVoltage(0).withSlot(0);
  private final NeutralOut neutralRequest = new NeutralOut();

  /**
   * @param kP 誤差 × kP＝伏特。轉速控制的誤差以每秒轉數計，位置控制以轉數計
   * @param kV 轉速前饋：每秒 1 轉需要幾伏特，約等於 12 ÷ 馬達空轉轉速（每秒轉數）
   */
  public CtreMotor(
      CANBus bus,
      int canId,
      boolean inverted,
      boolean brake,
      double statorLimitAmps,
      double kP,
      double kV) {
    motor = new TalonFX(canId, bus);

    var config = new TalonFXConfiguration();
    config.MotorOutput.Inverted =
        inverted ? InvertedValue.Clockwise_Positive : InvertedValue.CounterClockwise_Positive;
    config.MotorOutput.NeutralMode = brake ? NeutralModeValue.Brake : NeutralModeValue.Coast;
    config.CurrentLimits.StatorCurrentLimit = statorLimitAmps;
    config.CurrentLimits.StatorCurrentLimitEnable = true;
    config.Slot0.kP = kP;
    config.Slot0.kV = kV;

    StatusCode status = StatusCode.StatusCodeNotInitialized;
    for (int i = 0; i < 5; ++i) {
      status = motor.getConfigurator().apply(config);
      if (status.isOK()) {
        break;
      }
    }
    if (!status.isOK()) {
      System.err.println("TalonFX " + canId + " 設定失敗：" + status);
    }
  }

  @Override
  public void setVoltage(double volts) {
    motor.setControl(voltageRequest.withOutput(volts));
  }

  @Override
  public void setVelocity(double rotationsPerSecond) {
    motor.setControl(velocityRequest.withVelocity(rotationsPerSecond));
  }

  @Override
  public void setPosition(double rotations) {
    motor.setControl(positionRequest.withPosition(rotations));
  }

  @Override
  public void stop() {
    motor.setControl(neutralRequest);
  }

  @Override
  public double getVelocity() {
    var signal = motor.getVelocity();
    return signal.getStatus().isOK() ? signal.getValue().in(RotationsPerSecond) : Double.NaN;
  }

  @Override
  public double getPosition() {
    var signal = motor.getPosition();
    return signal.getStatus().isOK() ? signal.getValue().in(Rotations) : Double.NaN;
  }
}
