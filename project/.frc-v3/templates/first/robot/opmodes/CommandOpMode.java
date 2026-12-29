package first.robot.opmodes;

import java.util.ArrayList;
import java.util.List;
import org.wpilib.command3.Command;
import org.wpilib.command3.Mechanism;
import org.wpilib.command3.Scheduler;
import org.wpilib.command3.Trigger;
import org.wpilib.driverstation.RobotState;
import org.wpilib.event.EventLoop;
import org.wpilib.opmode.OpMode;

/**
 * 所有 OpMode 的共同底層：讓按鍵綁定只在「啟用中」有效，離開模式時全部清乾淨。
 *
 * <p>為什麼需要（WPILib 2027 Alpha 的行為）：
 *
 * <ul>
 *   <li>在 Driver Station 選到模式時，還沒啟用，建構子就會執行，排程器也一直在跑。直接綁定的話，停用時碰到按鍵，命令照樣會排進去，一啟用機構就會動。
 *   <li>同一個模式停用再啟用，建構子會重跑，但舊綁定還在，一個按鍵會觸發兩次。
 * </ul>
 *
 * <p>用法：每個按鍵都先包 {@code on(...)}，其他條件接在後面，例如 {@code on(robot.driver.faceDown()).onTrue(...)}、
 * {@code on(a).debounce(Seconds.of(0.1)).onTrue(...)}、{@code on(a).and(on(b)).whileTrue(...)}。
 */
public abstract class CommandOpMode implements OpMode {
  private final Scheduler scheduler = Scheduler.getDefault();
  private final List<EventLoop> buttons = new ArrayList<>();
  private final List<Runnable> cleanups = new ArrayList<>();
  private final Command keepAlive = Command.noRequirements(_ -> {}).named("KeepButtonAlive");
  private final Runnable pollWhenEnabled =
      () -> {
        if (isRobotEnabled()) {
          buttons.forEach(EventLoop::poll);
        }
      };

  @SuppressWarnings("this-escape")
  protected CommandOpMode() {
    scheduler.getDefaultEventLoop().bind(pollWhenEnabled);
  }

  /** 測試時可以覆寫，正常使用不用改。 */
  protected boolean isRobotEnabled() {
    return RobotState.isEnabled();
  }

  /**
   * 包裝一個按鍵。停用時不會有反應；啟用當下如果按著，要先放開再按才算數。
   *
   * <p>一定要直接放按鍵本身（{@code on(driver.faceDown())}），不要先組合再放進來：切換模式後，Alpha 版的組合條件會停止更新。
   */
  protected final Trigger on(Trigger button) {
    button.onTrue(keepAlive); // 按鍵物件會被重複使用，離開模式後會停止更新；綁一個空命令讓它恢復
    scheduler.getDefaultEventLoop().unbind(pollWhenEnabled);
    scheduler.getDefaultEventLoop().bind(pollWhenEnabled); // 排到按鍵後面，讀到的才是這一圈的狀態
    EventLoop loop = new EventLoop();
    boolean[] released = {false};
    Trigger gated =
        new Trigger(
            scheduler,
            loop,
            () -> {
              boolean pressed = button.getAsBoolean();
              released[0] |= isRobotEnabled() && !pressed;
              return released[0] && pressed;
            });
    loop.poll(); // 先記住「沒有按」，啟用那一刻才不會誤觸 onFalse
    buttons.add(loop);
    return gated;
  }

  /** 設定只在這個模式生效的預設指令，離開模式時還原成機構原本的預設指令。 */
  protected final void setDefaultCommand(Mechanism mechanism, Command command) {
    Command previous = mechanism.getDefaultCommand();
    mechanism.setDefaultCommand(command);
    if (previous != null) {
      cleanups.add(() -> mechanism.setDefaultCommand(previous));
    }
  }

  /** 停用或切換模式時執行：按鍵全部失效、執行中的命令全部取消、預設指令還原。 */
  @Override
  public void close() {
    scheduler.getDefaultEventLoop().unbind(pollWhenEnabled);
    buttons.clear();
    for (int i = cleanups.size() - 1; i >= 0; i--) {
      cleanups.get(i).run();
    }
    cleanups.clear();
    scheduler.cancelAll(); // 停用就全部停下來，避免切換開關類的命令留到下次啟用
  }
}
