package first.robot.opmodes;

import static org.wpilib.units.Units.Seconds;

import first.robot.Robot;
import first.robot.routines.ScoreRoutines;
import org.wpilib.command3.Command;
import org.wpilib.command3.Scheduler;
import org.wpilib.opmode.Autonomous;

/**
 * 自動模式。
 *
 * <p>建構子在 Driver Station「選到」這個模式時就會執行，那時機器人還沒啟用。所以要在 start() 才開始，在 end() 取消。
 */
@Autonomous(name = "Drive and Shoot")
public class DriveAndShootAuto extends CommandOpMode {
  private final Command routine;

  public DriveAndShootAuto(Robot robot) {
    routine =
        Command.noRequirements(
                coroutine -> {
                  coroutine.await(robot.drive.driveFor(3.0, Seconds.of(1.5)));
                  coroutine.await(ScoreRoutines.shoot(robot.flywheel, robot.feeder));
                })
            .named("DriveAndShootAuto");
  }

  @Override
  public void start() {
    Scheduler.getDefault().schedule(routine);
  }

  @Override
  public void end() {
    Scheduler.getDefault().cancel(routine);
  }
}
