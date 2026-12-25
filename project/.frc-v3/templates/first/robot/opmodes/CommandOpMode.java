package first.robot.opmodes;

import java.util.ArrayList;
import java.util.List;
import org.wpilib.command3.Command;
import org.wpilib.command3.Mechanism;
import org.wpilib.command3.Scheduler;
import org.wpilib.command3.Trigger;
import org.wpilib.opmode.OpMode;

/**
 * 所有 OpMode 的共同底層。
 *
 * <p>為什麼需要：在 2027 Alpha 7，同一個 OpMode「停用再啟用」會重新執行建構子，但舊的按鍵綁定不會消失，造成一個按鍵觸發兩次、
 * toggleOnTrue 關不掉馬達；另外在手動模式改過的預設指令若沒有還原，切到自動模式時還會殘留。
 * 綁定前用 on(...) 登記、設定模式專用預設指令用 setDefaultCommand(...)，關閉時就會統一清理與還原。
 */
public abstract class CommandOpMode implements OpMode {
  private final List<Trigger> triggers = new ArrayList<>();
  private final List<Runnable> cleanups = new ArrayList<>();

  /** 登記並回傳同一個 Trigger。綁定一律寫成 on(robot.driver.faceDown()).onTrue(...)。 */
  protected final Trigger on(Trigger trigger) {
    triggers.add(trigger);
    return trigger;
  }

  /** 設定只在這個模式生效的預設指令，模式關閉時取消它並還原機構原本的預設指令（例如 stop）。 */
  protected final void setDefaultCommand(Mechanism mechanism, Command command) {
    Command previous = mechanism.getDefaultCommand();
    mechanism.setDefaultCommand(command);
    cleanups.add(
        () -> {
          mechanism.setDefaultCommand(previous != null ? previous : mechanism.idle());
          Scheduler.getDefault().cancel(command);
        });
  }

  @Override
  public void close() {
    RuntimeException firstError = null;
    for (Trigger trigger : triggers) {
      try {
        trigger.unbind();
      } catch (RuntimeException e) {
        if (firstError == null) {
          firstError = e;
        }
      }
    }
    triggers.clear();
    for (int i = cleanups.size() - 1; i >= 0; i--) {
      try {
        cleanups.get(i).run();
      } catch (RuntimeException e) {
        if (firstError == null) {
          firstError = e;
        }
      }
    }
    cleanups.clear();
    if (firstError != null) {
      throw firstError;
    }
  }
}
