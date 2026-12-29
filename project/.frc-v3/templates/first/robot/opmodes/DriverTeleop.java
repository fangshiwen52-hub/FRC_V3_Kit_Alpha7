package first.robot.opmodes;

import first.robot.Robot;
import first.robot.mechanisms.Arm;
import first.robot.routines.ScoreRoutines;
import org.wpilib.command3.Command;
import org.wpilib.opmode.Teleop;

/** 手動模式。按鍵綁定寫在建構子，每個按鍵都包 on(...)，只在這個模式啟用中有效。 */
@Teleop(name = "Driver Teleop")
public class DriverTeleop extends CommandOpMode {
  public DriverTeleop(Robot robot) {
    var driver = robot.driver;

    // 搖桿往前是負值，所以加負號。用 () -> 傳進去，每個週期才會重新讀值。
    // 用 CommandOpMode.setDefaultCommand 登記，切到自動模式時會自動還原成 Drive.Stop。
    setDefaultCommand(
        robot.drive, robot.drive.tankDrive(() -> -driver.getLeftY(), () -> -driver.getRightY()));

    // 按住：放開就取消
    on(driver.leftTrigger()).whileTrue(ScoreRoutines.intake(robot.arm, robot.intake));
    on(driver.dpadUp()).whileTrue(robot.intake.spin(-4.0));

    // 按一下：跑到自己結束
    on(driver.rightTrigger()).onTrue(ScoreRoutines.shoot(robot.flywheel, robot.feeder));
    on(driver.dpadDown()).onTrue(robot.arm.moveTo(Arm.STOWED));

    // 不占用機構的動作
    on(driver.start())
        .onTrue(Command.noRequirements(_ -> System.out.println("Start")).named("PrintStart"));
  }
}
