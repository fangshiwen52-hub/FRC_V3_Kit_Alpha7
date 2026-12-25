// 檔案用途：規範書對照表的「實編驗證檔」。
// 規範書裡列出的每一個 Commands v3 寫法與 2027 改名 API 都集中在這裡用真實 JDK 25 + 官方 API JAR 編譯一次，
// 確保文件裡的每一行範例都是能編譯通過的真實語法，而不是憑記憶寫的。
// 執行方式：在工具包根目錄執行 python maintainer/build.py --test。
import static org.wpilib.units.Units.Seconds;
import java.util.function.DoubleSupplier;
import org.wpilib.command3.*;
import org.wpilib.command3.button.CommandGamepad;
import org.wpilib.driverstation.*;
import org.wpilib.math.linalg.*;
import org.wpilib.math.util.MathUtil;
import org.wpilib.telemetry.Telemetry;

class Snippets implements Mechanism {
  void a() {}
  void b() {}
  boolean ok() { return true; }
  Command drive(DoubleSupplier v) { return runRepeatedly(() -> v.getAsDouble()).named("名稱"); }

  void table(Command x, Command y, Mechanism m, CommandGamepad g) {
    Command[] all = {
      runRepeatedly(() -> a()).named("名稱"),
      run(coroutine -> a()).named("名稱"),
      run(coroutine -> { a(); coroutine.park(); }).whenCanceled(() -> b()).named("名稱"),
      Command.sequence(x, y).named("名稱"),
      Command.parallel(x, y).named("名稱"),
      Command.race(x, y).named("名稱"),
      Command.waitFor(Seconds.of(1)).named("名稱"),
      x.withTimeout(Seconds.of(2)),
      run(coroutine -> a()).withPriority(5).named("名稱"),
      run(coroutine -> a()).until(() -> !ok()).named("名稱"),
      Command.requiring(this, m).executing(coroutine -> a()).named("名稱"),
      drive(() -> -g.getLeftY()),
      Command.noRequirements(coroutine -> {
        coroutine.await(x); coroutine.await(y);
        coroutine.awaitAll(x, y);
        coroutine.awaitAny(x, y);
        coroutine.fork(x); coroutine.await(y);
        coroutine.wait(Seconds.of(0.5));
        if (coroutine.waitUntil(() -> ok(), Seconds.of(2)).timedOut()) { return; }
        while (true) { coroutine.await(x); coroutine.yield(); }
      }).named("名稱"),
    };
    Scheduler.getDefault().schedule(all[0]);
    Scheduler.getDefault().cancel(all[0]);
    g.rightTrigger().debounce(Seconds.of(0.8)).onTrue(x);
    double t = g.getRightTrigger() + g.getLeftTrigger() + MathUtil.applyDeadband(0.5, 0.1);
    Trigger[] keys = {g.dpadUp(), g.dpadDown(), g.dpadLeft(), g.dpadRight(), g.faceDown(), g.faceRight(), g.faceLeft(), g.faceUp()};
    var al = MatchState.getAlliance(); double mt = MatchState.getMatchTime();
    boolean en = RobotState.isEnabled() || RobotState.isDisabled() || RobotState.isAutonomous() || RobotState.isTeleop();
    Telemetry.log("A", t + mt); Object v = VecBuilder.fill(1, 2, 3); Matrix<?, ?> mx = null;
    boolean c = g.getHID().isConnected();
  }
}
