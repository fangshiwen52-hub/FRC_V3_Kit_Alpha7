package first.robot.mechanisms;

import first.robot.hardware.Motor;
import org.wpilib.command3.Command;
import org.wpilib.command3.Mechanism;
import org.wpilib.units.measure.Time;

/** 單顆馬達的滾輪，可當 Intake、Feeder、Indexer。示範：持續動作與定時動作的收尾差別。 */
public class Roller implements Mechanism {
  private final String name;
  private final Motor motor;

  public Roller(String name, Motor motor) {
    this.name = name;
    this.motor = motor;
    setDefaultCommand(stop());
  }

  /** 同一個類別會建立多個物件時，要用名稱區分，記錄才看得懂。 */
  @Override
  public String getName() {
    return name;
  }

  public Command stop() {
    return runRepeatedly(motor::stop)
        .withPriority(Command.LOWEST_PRIORITY)
        .named(name + ".Stop");
  }

  /** 持續轉，不會自己結束。給 whileTrue 或 fork 用，不要 await。 */
  public Command spin(double volts) {
    return runRepeatedly(() -> motor.setVoltage(volts))
        .whenCanceled(motor::stop)
        .named(name + ".Spin");
  }

  /** 轉一段時間後自己結束，可以 await。 */
  public Command spinFor(double volts, Time duration) {
    return run(coroutine -> {
          motor.setVoltage(volts);
          coroutine.wait(duration);
          motor.stop(); // 自然結束時 whenCanceled 不會執行，所以這裡一定要停
        })
        .whenCanceled(motor::stop)
        .named(name + ".SpinFor");
  }
}
