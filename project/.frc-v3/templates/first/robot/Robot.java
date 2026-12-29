package first.robot;

import first.robot.hardware.RevMotor;
import first.robot.mechanisms.Arm;
import first.robot.mechanisms.Drive;
import first.robot.mechanisms.Flywheel;
import first.robot.mechanisms.Roller;
import org.wpilib.command3.Scheduler;
import org.wpilib.command3.button.CommandGamepad;
import org.wpilib.driverstation.RobotState;
import org.wpilib.framework.OpModeRobot;
import org.wpilib.hardware.bus.CANPort;

/**
 * 機器人本體：每個機構只在這裡 new 一次，OpMode 透過這個物件取用。
 *
 * <p>下面的 CAN ID、方向、電流上限、軟限位、kP、kV 都是示範數值，一定要跟隊員確認後改成你們機器人的。
 */
public class Robot extends OpModeRobot {
  private static final CANPort CAN = CANPort.CAN_S0;

  public final CommandGamepad driver = new CommandGamepad(0);

  public final Drive drive =
      new Drive(
          new RevMotor(CAN, 1, false, true, 40, 0.0001, 0),
          new RevMotor(CAN, 2, true, true, 40, 0.0001, 0));
  public final Flywheel flywheel =
      new Flywheel(new RevMotor(CAN, 3, false, false, 40, 0.0002, 12.0 / 5676.0));
  public final Roller feeder =
      new Roller("Feeder", new RevMotor(CAN, 4, false, true, 20, 0.0001, 0));
  public final Roller intake =
      new Roller("Intake", new RevMotor(CAN, 5, false, true, 30, 0.0001, 0));
  public final Arm arm =
      new Arm(
          new RevMotor(CAN, 6, false, true, 30, 0.05, 0).withSoftLimits(Arm.STOWED, Arm.DOWN),
          RobotState::isDisabled);

  /** 整個專案只能在這裡呼叫一次 Scheduler.run()，漏掉的話所有命令都不會動。 */
  @Override
  public void robotPeriodic() {
    Scheduler.getDefault().run();
  }
}
