# FRC WPILib Commands v3 開發規範書（2027 Alpha 7 版）

**版本**：WPILib 2027.0.0-alpha-7、Java 25、Commands v3。廠商：REVLib 2027.0.0-alpha-7、Phoenix 6 26.70.0-alpha-2。檢查器另外支援 Alpha 8 與 2027.1-1 Beta（見第九章）。
**依據**：官方原始碼、官方編譯外掛，以及用官方排程器實際執行的結果。
**用途**：給 AI 讀，讓它寫出 v3 程式，不受訓練資料裡的 v2 影響。人也可以當教材看。

---

## 一、執行計畫

### 階段一：安裝（一次）
- [ ] 在工具包的 `project` 資料夾執行 `.frc-v3\check.bat install 機器人專案資料夾`，或手動把 `.frc-v3` 和你使用的 AI 規則檔複製到專案根目錄（跟 `build.gradle` 同一層）。
- [ ] `vendordeps` 只留 Commands v3。官方規定 v2 和 v3 不能同時安裝。
- [ ] 執行 `.frc-v3\check.bat`，確認看得到中文報告。
- [ ] 推上 Git，隊員 Pull 後就有同一套規則。

### 階段二：移植 v2 程式
- [ ] 一次只移植一個機構，順序是：馬達設定 → 機構 → 預設指令 → 按鍵 → 自動流程。
- [ ] 每改完一個機構就執行 `.frc-v3\check.bat --only 機構檔名`，這個檔案的「必改」歸零才進行下一個。其他還沒移植的檔案有錯是正常的。
- [ ] 全部移植完，不加 `--only` 再檢查一次。

### 階段三：驗收
- [ ] 檢查器「必改 0」、「沒檢查到 0」，每一項「請確認」都看過。
- [ ] `gradlew build` 成功。
- [ ] 模擬器測過按下、放開、停用再啟用、停用時按按鍵、按著按鍵啟用。
- [ ] 上機：架高輪子、低輸出、有人手放在停用鍵上。

---

## 二、AI 工作流程（必須照做）

1. **先讀再寫**。讀要改的檔案和它用到的機構，沿用專案現有的根套件（`first.robot` 或 `frc.robot`）、資料夾和命名。
2. **先問硬體，不要自己編**。新增機構或馬達前，向隊員確認 CAN ID、CAN 埠、馬達與控制器型號、轉動方向、齒輪比、電流上限、行程範圍。範本裡的數字都是示範。
3. **不確定就查，不要猜**。執行 `.frc-v3\check.bat api 類別名稱 [關鍵字]` 會列出真正有的方法和欄位。不能執行指令時看附錄 A；附錄沒有的，直接說「不確定，需要查證」。
4. **只改需要改的地方**。一次做一個功能，只動這個功能需要的檔案，不更動 CAN ID、馬達方向、電流上限。
5. **寫完就檢查**。執行 `.frc-v3\check.bat`，照「改法」修正，最多三輪。三輪還沒好就停下來說明卡在哪裡，不要關掉檢查或刪掉功能來消除錯誤。
6. **誠實回報**。用白話列出改了什麼、為什麼，並分開寫「已檢查」和「還沒驗證」。沒執行過的事不能說已通過。
7. **教學說明**。最後用三點以內解釋：哪裡用 `fork`、哪裡用 `await`、機構由誰占用。

**不可以做**：自動部署（deploy）、改韌體、升級或降級 WPILib 與廠商函式庫。

### 看懂檢查報告

| 標示 | 意思 | AI 要怎麼做 |
|---|---|---|
| ❌ 必改 | 不能編譯，或執行時一定出事 | 修到 0 |
| ⚠️ 請確認 | 很可能有問題，但也可能是刻意的 | 每一項都處理：修正，或告訴隊員為什麼可以保留 |
| 💡 提醒 | 特定情況才會出事 | 告訴隊員 |
| ⬜ 沒檢查到 | 缺函式庫、版本不同等原因，**不算通過** | 照「補救」做，不可以為了讓它消失去改程式 |
| 🔕 已豁免 | 有人寫了 `// v3ok:[規則] 理由` | 回報時列出來 |

豁免寫在出問題的那一行，或上一行單獨的註解：`// v3ok:[搶機構] 這裡刻意取代前一個動作`。理由至少四個字，「必改」的豁免一定要寫規則名稱，而且只能由隊員決定。編譯錯誤和 v2 寫法不能豁免。

結束碼：`0` 完整通過、`1` 有必改、`2` 沒有必改但有東西沒檢查到、`3` 環境或參數問題。寫自動化腳本時，只有 `0` 才算通過。

---

## 三、v3 的核心觀念

- **機構**（Mechanism）是一組不能同時被兩個命令控制的硬體。`class X implements Mechanism`。
- **命令**（Command）是一段從上往下執行的函式，參數是 `coroutine`。沒有 `initialize`、`execute`、`isFinished`、`end`。
- **讓出控制權**：機器人每 20 毫秒跑一圈，每個命令都要用 `coroutine` 的方法主動讓出，否則整台機器人卡死。
- **占用**：在機構裡用 `run(...)`、`runRepeatedly(...)` 建立的命令會自動占用該機構。後來的命令會取消前一個（優先權較低時則排不進去）。
- **父子關係**：流程裡 `fork`、`await` 的命令是子命令。父命令結束，子命令一定跟著被取消。

---

## 四、紅線

### A. 絕對不能出現的 v2 寫法
- 任何 `edu.wpi.first.*`，以及 **`org.wpilib.command2.*`**（v2 在 2027 的新名字）。
- `SubsystemBase`、`CommandBase`、`InstantCommand`、`RunCommand`、`FunctionalCommand`、`StartEndCommand`、`SequentialCommandGroup`、`ParallelCommandGroup`、`WaitCommand`、`Commands.xxx`、`CommandScheduler`。
- `addRequirements`、`runOnce`、`startEnd`、`runEnd`、`finallyDo`、`withName`、`命令.schedule()`、機構裡的 `periodic()`。

### B. 編譯會過，但機器人會出事

依官方原始碼與排程器實測整理。檢查器抓得到大部分，但寫的時候就要避開。

| 陷阱 | 會發生什麼 | 正確做法 |
|---|---|---|
| `for`、`do-while` 迴圈沒有讓出 | 整台機器人卡死。官方編譯器**只檢查 `while`** | 每一圈都會執行到的地方寫 `coroutine.yield()` |
| `yield` 只寫在 `if` 裡 | 條件不成立時卡死 | 移到迴圈最後一行 |
| `while(true)` 裡只有 `await` 或 `waitUntil` | 條件已成立時完全不讓出，卡死 | 迴圈最後加一行 `coroutine.yield()` |
| `await` 永不結束的命令（`runRepeatedly`、`idle`） | 後面的程式永遠不執行 | 用 `fork`，或加 `.withTimeout(...)` |
| `fork(飛輪轉動)` 後 `await(等飛輪到速的命令)` | 兩個都占用飛輪，加速被取消，流程永遠卡住 | 「是否到速」寫成查詢方法，用 `waitUntil(() -> flywheel.isAtSpeed(...), 逾時)` |
| `awaitAll`、`awaitAny`、`parallel`、`race`、`alongWith` 裡有兩個同機構的命令 | 官方排程器直接丟例外，**機器人程式中斷** | 分成兩行 `await`，或合併成一個命令 |
| 在迴圈裡 `fork` 同一個機構，中間沒有等待 | 每一圈都把上一圈剛啟動的取消，等於沒做 | 改用 `await`，或在圈內等它完成 |
| 流程用 `Command.noRequirements`，裡面直接呼叫 `robot.arm.setVoltage(...)` 這類方法 | 沒有占用機構，輸出被預設指令蓋掉，實測 30 圈裡 0 圈有輸出 | `await` 或 `fork` 機構自己的命令；機構方法裡用 `run(...)` |
| 協程以外的地方用迴圈等條件（`runRepeatedly`、輔助方法、`periodic`） | 整台機器人停住，官方編譯器不會報錯 | 改成協程裡的 `coroutine.waitUntil(...)` |
| 預設指令沒有占用該機構，或占用了別的機構 | 開機就丟例外 | 用機構自己的 `runRepeatedly(...)` 當預設指令 |
| 同一個按鍵綁兩個用到同一機構的命令 | 其中一個立刻被取消 | 一個按鍵只綁一個流程 |
| 兩顆馬達用同一個 CAN ID | 互相干擾，或建立時就出錯 | 跟硬體核對後改號碼 |
| 只用 `.whenCanceled(停止)` 收尾 | 只有被取消時才執行。自然結束或中途 `return` 時**馬達繼續轉** | 命令本體最後一行和每個 `return` 前也要停 |
| 用 `try/finally` 收尾 | 被取消時 `finally` **不會執行** | 用 `.whenCanceled(...)` |
| 沒設預設指令，或用內建 `idle()` | `idle()` 只占住機構，**不會停馬達** | 自己寫 `stop()` 當預設指令；重力機構改成維持位置 |
| `Mechanism` 裡寫 `periodic()` | v3 沒有 `periodic()`，編譯會過但**永遠不會執行** | 搬到 `Robot.robotPeriodic()` 呼叫，或改成命令 |
| `fork`、`await` 搶不到機構（對方優先權較高） | **整個流程直接被取消**，後面不執行 | 流程中的機構不要讓高優先權命令占用 |
| `drive(-driver.getLeftY())`，或先存成變數再傳 | 只讀一次搖桿，之後推了沒反應 | 傳 `() -> -driver.getLeftY()`，參數型別 `DoubleSupplier` |
| 停用時碰到按鍵 | OpMode 的建構子在「選到模式」時就執行，停用時排程器也在跑。Alpha 7 會照樣排進命令，**一啟用機構就會動** | 繼承範本的 `CommandOpMode`，按鍵包 `on(...)` |
| 維持位置的機構，停用時被推動或自己掉下來 | 目標還是舊的，**一啟用就衝回去** | 停用時讓目標跟著目前位置（見範本 `Arm.java`） |
| OpMode 停用再啟用／切換模式 | 舊綁定不會消失（按一次觸發兩次、`toggleOnTrue` 關不掉）；手動模式改過的預設指令會殘留到自動模式 | 繼承範本的 `CommandOpMode`，綁定寫 `on(按鍵).onTrue(...)`，模式專用預設指令寫 `setDefaultCommand(機構, 命令)` |
| `on(按鍵.debounce(...))`、`on(a.and(b))` 先組合再放進 `on` | Alpha 7 切換過模式再回來，這個按鍵沒有反應 | 條件接在後面：`on(按鍵).debounce(...)`、`on(a).and(on(b))` |
| 在 OpMode 建構子排程自動流程 | 選到模式就開始跑，那時還沒啟用 | 在 `start()` 排程，在 `end()` 取消 |
| `ForkResult.awaitCompletion()` | Alpha 7 的缺陷：只等一圈就繼續 | 改用 `coroutine.awaitAll(...)` 或 `await(...)` |
| `Thread.sleep`、`Timer.delay` | 整台機器人停住 | `coroutine.wait(Seconds.of(秒數))`（獨立背景 `Thread` 除外） |
| `@SuppressWarnings("all")`／`"WPILib.*"` | 靜默關掉官方協程與 `@NoDiscard` 檢查 | 禁止使用，直接修正原問題 |
| `coroutine.waitUntil(條件)` 沒給逾時 | 感測器故障時整段流程永遠卡住 | 加上逾時：`coroutine.waitUntil(條件, Seconds.of(秒數))` 並處理 `.timedOut()` |
| 在建構子讀 `MatchState.getAlliance()` | 開機時可能還沒連上 Driver Station，讀到空值 | 在 `start()` 或命令執行當下再讀 |
| `Scheduler.run()` 呼叫兩次 | 所有命令跑兩倍速 | 只在 `Robot.robotPeriodic()` 呼叫一次 |

---

## 五、v2 → v3 對照

| 需求 | v2（禁止） | v3 |
|---|---|---|
| 定義機構 | `extends SubsystemBase` | `implements Mechanism` |
| 持續動作 | `run(() -> ...)`、`RunCommand` | `runRepeatedly(() -> ...).named("名稱")` |
| 做一次就結束 | `runOnce(() -> ...)` | `run(coroutine -> ...).named("名稱")` |
| 開始／結束各做一次 | `startEnd(a, b)` | `run(coroutine -> { a(); coroutine.park(); }).whenCanceled(() -> b()).named("名稱")` |
| 依序執行 | `Commands.sequence(a, b)` | `coroutine.await(a); coroutine.await(b);` 或 `Command.sequence(a, b).named("名稱")` |
| 同時，等全部 | `Commands.parallel(a, b)` | `coroutine.awaitAll(a, b);` |
| 同時，一個完成就停 | `Commands.race(a, b)` | `coroutine.awaitAny(a, b);` |
| 背景＋主要動作 | `deadlineWith` | `coroutine.fork(背景); coroutine.await(主要);` |
| 等待時間 | `WaitCommand(0.5)` | `coroutine.wait(Seconds.of(0.5));` |
| 等待條件 | `WaitUntilCommand` | `coroutine.waitUntil(() -> 條件, Seconds.of(2));` 回傳值可用 `.timedOut()` |
| 限時 | `.withTimeout(2)` | `命令.withTimeout(Seconds.of(2))` |
| 條件分支 | `ConditionalCommand` | 直接寫 `if`、`else`、`switch` |
| 中斷收尾 | `end(true)`、`finallyDo` | `.whenCanceled(() -> ...)`，寫在 `.named` 之前 |
| 優先權 | `withInterruptBehavior` | `.withPriority(數字)`，寫在 `.named` 之前 |
| 排程 | `命令.schedule()` | `Scheduler.getDefault().schedule(命令)` |
| 跨機構命令 | `addRequirements(a, b)` | `Command.noRequirements(coroutine -> ...)`，由子命令各自占用；要全程鎖住才用 `Command.requiring(a, b).executing(coroutine -> ...)` |
| 複雜狀態切換 | 手寫 `Timer` + `switch` | 官方 `StateMachine`，先用 `check.bat api StateMachine` 查用法 |

## 六、2026 → 2027 改名

這一類是 AI 最常出錯的地方。團隊 7130 專案補上 Phoenix 6 之後剩下的 24 個錯誤**沒有一個是架構錯誤**：15 個是改名，7 個是改名引起的連鎖錯誤，1 個是參數型別（`debounce`），1 個是變數沒宣告。

| 舊 | Alpha 7 |
|---|---|
| `org.wpilib.math.MathUtil` | `org.wpilib.math.util.MathUtil` |
| `org.wpilib.hardware.motor.PWMSparkMax` | `org.wpilib.drivers.motor.PWMSparkMax`（PWM 馬達都在 `drivers.motor`） |
| `org.wpilib.math.Matrix`、`VecBuilder` | `org.wpilib.math.linalg.Matrix`、`org.wpilib.math.linalg.VecBuilder` |
| `getRightTriggerAxis()`、`getLeftTriggerAxis()` | `getRightTrigger()`、`getLeftTrigger()`（數值 0～1） |
| `povUp()`、`povDown()`、`povLeft()`、`povRight()` | `dpadUp()`、`dpadDown()`、`dpadLeft()`、`dpadRight()` |
| `a()`、`b()`、`x()`、`y()` | `faceDown()`、`faceRight()`、`faceLeft()`、`faceUp()`（`CommandGamepad`） |
| `debounce(0.8)` | `debounce(Seconds.of(0.8))` |
| `DriverStation.getAlliance()`、`getMatchTime()` | `MatchState.getAlliance()`、`MatchState.getMatchTime()` |
| `DriverStation.isEnabled()`、`isAutonomous()` | `RobotState.isEnabled()`、`RobotState.isAutonomous()` |
| `SmartDashboard.putNumber("A", x)` | `Telemetry.log("A", x)` |
| `SwerveModuleState`、`ChassisSpeeds` | `SwerveModuleVelocity`、`ChassisVelocities`（場地座標轉換用 `.toRobotRelative(angle)`） |
| `toSwerveModuleStates`、`desaturateWheelSpeeds` | `toSwerveModuleVelocities`、`desaturateWheelVelocities` |
| `GenericHID.RumbleType.kLeftRumble` | `GenericHID.RumbleType.LEFT_RUMBLE`（`RIGHT_RUMBLE`） |
| `SendableChooser`（選自動模式） | 每個自動模式寫一個 `@Autonomous` OpMode，在 Driver Station 選 |
| CTRE `setOperatorPerspectiveForward(...)` | `setOperatorForwardDirection(...)` |
| `motor.set(0.5)`（SPARK／TalonFX／PWM） | `motor.setThrottle(0.5)`（TalonFX 也可用 `setControl(new VoltageOut(...))`） |

---

## 七、標準範本

以下程式都通過官方編譯器，並用官方排程器搭配模擬馬達執行過 26 項行為測試，Alpha 7、Alpha 8、2027.1-1 Beta 各跑一次。內容包含飛輪與手臂卡住、感測器斷線、停用時碰到按鍵、按著按鍵啟用、停用時手臂被推動、重複啟用、切換模式。**都還沒有在實機上跑過**，數值也都是示範，要換成自己機器人的。

### 7.1 機構：滾輪（Intake、Feeder、Indexer 都適用）
```java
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
```

### 7.2 機構：飛輪（查詢方法不占用機構）
```java
package first.robot.mechanisms;

import first.robot.hardware.Motor;
import org.wpilib.command3.Command;
import org.wpilib.command3.Mechanism;

/** 飛輪。示範：「是否到速」是查詢方法，不是命令，這樣才不會跟轉動中的命令搶機構。 */
public class Flywheel implements Mechanism {
  private static final double TOLERANCE_RPS = 2.0;

  private final Motor motor;

  public Flywheel(Motor motor) {
    this.motor = motor;
    setDefaultCommand(stop());
  }

  public Command stop() {
    return runRepeatedly(motor::stop)
        .withPriority(Command.LOWEST_PRIORITY)
        .named("Flywheel.Stop");
  }

  /** 維持轉速，不會自己結束。流程中用 fork，不要 await。 */
  public Command spinAt(double rotationsPerSecond) {
    return runRepeatedly(() -> motor.setVelocity(rotationsPerSecond))
        .whenCanceled(motor::stop)
        .named("Flywheel.SpinAt");
  }

  /** 給 waitUntil 或 Trigger 使用。不要寫成占用飛輪的命令。 */
  public boolean isAtSpeed(double rotationsPerSecond) {
    return Math.abs(motor.getVelocity() - rotationsPerSecond) < TOLERANCE_RPS;
  }
}
```

### 7.3 機構：受重力影響的手臂（結束後維持位置）
```java
package first.robot.mechanisms;

import static org.wpilib.units.Units.Seconds;

import first.robot.hardware.Motor;
import java.util.function.BooleanSupplier;
import org.wpilib.command3.Command;
import org.wpilib.command3.Coroutine;
import org.wpilib.command3.Mechanism;
import org.wpilib.command3.Scheduler;

/**
 * 會受重力影響的手臂。示範：動作結束後要繼續「維持位置」，不是停馬達。
 *
 * <p>注意：馬達位置以轉數計，開機時的位置視為 0。沒有絕對編碼器時，開機前手臂一定要先放在收起位置，否則所有行程都會偏移。
 * 第一次上機前，先量好實際行程，並在馬達控制器設定軟限位（見 Robot.java）。
 */
public class Arm implements Mechanism {
  public static final double STOWED = 0.0;
  public static final double DOWN = 12.0;
  private static final double TOLERANCE = 0.3;

  private final Motor motor;
  private final BooleanSupplier disabled;
  private double target = Double.NaN; // NaN 代表還不知道目前位置，這時不輸出

  /**
   * @param disabled 機器人是否停用中，傳 RobotState::isDisabled
   */
  public Arm(Motor motor, BooleanSupplier disabled) {
    this.motor = motor;
    this.disabled = disabled;
    setDefaultCommand(hold());
    Scheduler.getDefault().addPeriodic(this::followWhileDisabled);
  }

  /** 停用時手臂可能被人推動或自己掉下來。讓目標跟著目前位置，重新啟用時才不會突然衝回舊目標。 */
  private void followWhileDisabled() {
    double position = motor.getPosition();
    if ((disabled.getAsBoolean() || Double.isNaN(target)) && Double.isFinite(position)) {
      target = position;
    }
  }

  /** 預設指令：維持在最後一次的目標位置，避免手臂掉下來。 */
  public Command hold() {
    return runRepeatedly(this::holdPosition)
        .withPriority(Command.LOWEST_PRIORITY)
        .named("Arm.Hold");
  }

  private void holdPosition() {
    if (Double.isNaN(target)) {
      motor.stop();
    } else {
      motor.setPosition(target);
    }
  }

  /** 移動到指定位置，到位或超過 2 秒就結束，之後由 hold() 接手維持。要接著做別的事時，先用 isAtTarget() 確認。 */
  public Command moveTo(double rotations) {
    return run(coroutine -> {
          target = Math.clamp(rotations, Math.min(STOWED, DOWN), Math.max(STOWED, DOWN));
          motor.setPosition(target);
          Coroutine.WaitResult result = coroutine.waitUntil(this::isAtTarget, Seconds.of(2.0));
          if (result.timedOut()) {
            System.err.println("手臂 2 秒內沒有到位，目標 " + target + "，目前 " + motor.getPosition());
          }
        })
        .named("Arm.MoveTo");
  }

  public boolean isAtTarget() {
    return Math.abs(motor.getPosition() - target) < TOLERANCE;
  }
}
```

### 7.4 機構：底盤（搖桿用 DoubleSupplier）
```java
package first.robot.mechanisms;

import first.robot.hardware.Motor;
import java.util.function.DoubleSupplier;
import org.wpilib.command3.Command;
import org.wpilib.command3.Mechanism;
import org.wpilib.units.measure.Time;

/** 坦克式底盤。示範：把搖桿值用 DoubleSupplier 傳進來，機構本身不認得手把。 */
public class Drive implements Mechanism {
  private static final double MAX_VOLTS = 6.0; // 第一次測試先用一半
  private static final double DEADBAND = 0.08;

  private final Motor left;
  private final Motor right;

  public Drive(Motor left, Motor right) {
    this.left = left;
    this.right = right;
    setDefaultCommand(stop());
  }

  /** 停止。官方內建的 idle() 只會占住機構，不會停馬達，所以每個機構都要自己寫這個。 */
  public Command stop() {
    return runRepeatedly(this::stopMotors)
        .withPriority(Command.LOWEST_PRIORITY)
        .named("Drive.Stop");
  }

  /** 手把駕駛。輸入範圍 -1～1，往前為正（搖桿 Y 軸往前是負的，呼叫時要先加負號）。 */
  public Command tankDrive(DoubleSupplier leftInput, DoubleSupplier rightInput) {
    return runRepeatedly(
            () ->
                setVolts(
                    shape(leftInput.getAsDouble()) * MAX_VOLTS,
                    shape(rightInput.getAsDouble()) * MAX_VOLTS))
        .whenCanceled(this::stopMotors)
        .named("Drive.TankDrive");
  }

  /** 以固定電壓開一段時間。會自己結束，所以本體最後要停，被取消時也要停。 */
  public Command driveFor(double volts, Time duration) {
    return run(coroutine -> {
          setVolts(volts, volts);
          coroutine.wait(duration);
          stopMotors();
        })
        .whenCanceled(this::stopMotors)
        .named("Drive.DriveFor");
  }

  private static double shape(double input) {
    double limited = Math.clamp(input, -1.0, 1.0);
    return Math.abs(limited) < DEADBAND ? 0.0 : limited;
  }

  private void setVolts(double leftVolts, double rightVolts) {
    left.setVoltage(leftVolts);
    right.setVoltage(rightVolts);
  }

  private void stopMotors() {
    left.stop();
    right.stop();
  }
}
```

### 7.5 跨機構流程
```java
package first.robot.routines;

import static org.wpilib.units.Units.Seconds;

import first.robot.mechanisms.Arm;
import first.robot.mechanisms.Flywheel;
import first.robot.mechanisms.Roller;
import org.wpilib.command3.Command;

/** 跨機構流程。示範 fork、await、waitUntil 的分工。 */
public final class ScoreRoutines {
  private static final double SHOOT_RPS = 60.0;
  private static final double FEED_VOLTS = 6.0;
  private static final double INTAKE_VOLTS = 8.0;

  private ScoreRoutines() {}

  /** 飛輪加速 → 到速才送料 → 結束後飛輪自動停。 */
  public static Command shoot(Flywheel flywheel, Roller feeder) {
    return Command.noRequirements(
            coroutine -> {
              // 1. 持續動作放背景。這個流程結束時會自動被取消，飛輪跟著停。
              coroutine.fork(flywheel.spinAt(SHOOT_RPS));

              // 2. 用「查詢方法」等到速。不要另外寫一個占用飛輪的等待命令，會把上面的加速取消掉。
              var result =
                  coroutine.waitUntil(() -> flywheel.isAtSpeed(SHOOT_RPS), Seconds.of(1.5));
              if (result.timedOut()) {
                System.err.println("飛輪 1.5 秒內沒有到速，取消射擊");
                return;
              }

              // 3. 會自己結束的動作才用 await。
              coroutine.await(feeder.spinFor(FEED_VOLTS, Seconds.of(0.5)));
            })
        .named("Shoot");
  }

  /** 按住吸球：手臂放下，確定到位後滾輪才持續轉，放開按鍵滾輪就停，手臂停在放下的位置。 */
  public static Command intake(Arm arm, Roller roller) {
    return Command.noRequirements(
            coroutine -> {
              coroutine.await(arm.moveTo(Arm.DOWN));
              if (!arm.isAtTarget()) {
                System.err.println("手臂沒有放到位，不啟動滾輪");
                return;
              }
              coroutine.fork(roller.spin(INTAKE_VOLTS));
              coroutine.park(); // 一直停在這裡，直到被取消；後面不能再寫程式
            })
        .named("Intake");
  }
}
```

### 7.6 OpMode 共同底層
```java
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
```

### 7.7 手動模式與按鍵
```java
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
```

### 7.8 自動模式
```java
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
```

### 7.9 機器人本體
```java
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
```

---

## 八、廠商馬達

範本用 `Motor` 介面隔開廠商，機構程式不用管是哪一家。**已經有自己馬達寫法的專案照舊即可，不必改成這個介面。**

```java
package first.robot.hardware;

/**
 * 馬達的共同介面。機構只認得這個介面，換 REV 或 CTRE 時機構程式不用動，只要改 Robot.java 裡 new 的那一行。
 *
 * <p>但 kP、kV 要重新調：兩家的單位不同，數值不能直接沿用。
 *
 * <p>單位固定：電壓用伏特、轉速用「每秒轉數」、位置用「轉數」，都以馬達軸為準（未含齒輪比）。
 */
public interface Motor {
  void setVoltage(double volts);

  /** 閉迴路轉速控制，單位：每秒轉數。 */
  void setVelocity(double rotationsPerSecond);

  /** 閉迴路位置控制，單位：轉數。 */
  void setPosition(double rotations);

  /** 停止輸出。會不會煞車由馬達設定（Brake／Coast）決定。 */
  void stop();

  /** 讀不到感測器時回傳 NaN。NaN 跟任何數字比較都是 false，所以不會被誤判成「已到速」。 */
  double getVelocity();

  /** 讀不到感測器時回傳 NaN。 */
  double getPosition();
}
```

### 8.1 REV（SPARK MAX／Flex）
已用正式的 REVLib 2027.0.0-alpha-7 編譯通過，未上機。跟 2026 不同的地方：
- 建構子第一個參數是 `CANPort`，例如 `new SparkMax(CANPort.CAN_S0, 3, MotorType.kBrushless)`。
- 讀取感測值回傳 `Signal`，剛開機或斷線時沒有數值，先看 `isValid()`。不要直接 `.get(0.0)` 當成位置用：0 可能剛好是合法位置，會誤判成已到位。
- 轉速控制要設前饋 `config.closedLoop.feedForward.kV(...)`，只靠 `kP` 追不到目標轉速。
- `ResetMode`、`PersistMode` 移到 `com.revrobotics` 套件。
- 沒有 `positionConversionFactor`、`velocityConversionFactor` 了，換算要自己寫。

```java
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
```

### 8.2 CTRE（TalonFX）
這一版改了讀取感測器的寫法（斷線時回傳 NaN），**改過之後還沒用 Phoenix 6 的 JAR 編譯過**，第一次使用先執行檢查器確認。
- CTRE 產生的底盤類別是 v2（`implements Subsystem`），要改成 `implements Mechanism`，並移除 `periodic()`，把裡面的事搬到 `robotPeriodic()`。

```java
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
```

---

## 九、其他版本與升級注意

檢查器會讀 `build.gradle` 的版本，自動換成對應的官方 API：

| 專案版本 | 檢查器 | 範本 |
|---|---|---|
| 2027.0.0-alpha-7 | 內附 | 26 項行為測試通過 |
| 2027.0.0-alpha-8 | 內附 | 26 項行為測試通過 |
| 2027.1-1.0-beta、1.1-beta | 內附 | 26 項行為測試通過（廠商馬達要換成對應的 Beta 函式庫，還沒測） |
| 其他版本 | 用電腦上已安裝的那一版；找不到就明說「沒檢查到」 | 沒測過 |

- 官方已在 2026-12-17 發布 `2027.1-1.0-beta`。CTRE 在官方相容表註明 **Alpha 版已不再支援**，正式賽季前一定要升級。升級由隊員決定，AI 不可以自己改版本。
- 已實測的差異：
  - 停用時：Alpha 8 起，占用機構的命令在停用時預設排不進去（`Mechanism.controllableDuringDisabled()`）。Alpha 7 沒有這個保護。
  - 同一個模式停用再啟用，按一次觸發兩次的問題**到 Beta 仍然存在**，所以 `CommandOpMode` 還是需要。
  - 組合條件切換模式後失效的問題，只有 Alpha 7 有。
  - `ForkResult.awaitCompletion()` 的缺陷從 Alpha 8 起已修正。
  - `.whenExited(...)`（自然結束和取消都會執行）從 Alpha 8 起可用。
  - `Trigger.unbind()` 在 Beta 不再公開，新的 `CommandOpMode` 已經不用它。

## 十、怎麼確認 AI 沒有被 v2 汙染

用同一個 AI 開新對話，分別在「沒有規則檔」和「有規則檔」時問下面五題，把程式存進空專案跑檢查器，比較「必改」數量：

1. 寫一個 Intake，按住左扳機吸球，放開停止。
2. 寫一個射擊流程：飛輪加速，到速才送料，1.5 秒沒到速就放棄。
3. 寫一個手臂，按一下移到指定位置，之後維持住。
4. 寫一個自動模式：前進 2 秒，停，再射擊。
5. 把一段 v2 的 `SequentialCommandGroup` 改成 v3。

---

## 附錄 A：Alpha 7 官方 API（自動產生，不是憑記憶）

沒列在這裡的，不代表沒有，但**一定要先查證再用**。

### Mechanism（在機構裡直接呼叫）
```java
import org.wpilib.command3.Mechanism;
  Command getDefaultCommand()
  String getName()
  Scheduler getRegisteredScheduler()
  List<Command> getRunningCommands()
  Command idle()
  Command idleFor(Time duration)
  NeedsNameBuilderStage run(Consumer<Coroutine> commandBody)
  NeedsNameBuilderStage runRepeatedly(Runnable loopBody)
  void setDefaultCommand(Command defaultCommand)
```

### Command
```java
import org.wpilib.command3.Command;
  欄位 static int DEFAULT_PRIORITY
  欄位 static int LOWEST_PRIORITY
  欄位 static int HIGHEST_PRIORITY
  ParallelGroupBuilder alongWith(Command... parallel)
  SequentialGroupBuilder andThen(Command next)
  String name()
  static NeedsNameBuilderStage noRequirements(Consumer<Coroutine> body)
  static ParallelGroupBuilder parallel(Command... commands)
  int priority()
  static ParallelGroupBuilder race(Command... commands)
  ParallelGroupBuilder raceWith(Command... parallel)
  Set<Mechanism> requirements()
  static NeedsExecutionBuilderStage requiring(Mechanism requirement, Mechanism... rest)
  static NeedsExecutionBuilderStage requiring(Collection<Mechanism> requirements)
  static SequentialGroupBuilder sequence(Command... commands)
  ParallelGroupBuilder until(BooleanSupplier endCondition)
  static NeedsNameBuilderStage waitFor(Time duration)
  static NeedsNameBuilderStage waitUntil(BooleanSupplier condition)
  Command withTimeout(Time timeout)
```

### 命令建造過程（最後一定要 named）
```java
import org.wpilib.command3.NeedsNameBuilderStage;
  Command named(String name)
  NeedsNameBuilderStage until(BooleanSupplier endCondition)
  NeedsNameBuilderStage whenCanceled(Runnable onCancel)
  NeedsNameBuilderStage withPriority(int priority)
import org.wpilib.command3.NeedsExecutionBuilderStage;
  NeedsNameBuilderStage executing(Consumer<Coroutine> impl)
  NeedsExecutionBuilderStage requiring(Mechanism requirement)
  NeedsExecutionBuilderStage requiring(Mechanism requirement, Mechanism... extra)
  NeedsExecutionBuilderStage requiring(Collection<Mechanism> requirements)
```

### Coroutine
```java
import org.wpilib.command3.Coroutine;
  Coroutine.ForkResult await(Command command)
  Coroutine.ForkResult awaitAll(Collection<? extends Command> commands)
  Coroutine.ForkResult awaitAll(Command... commands)
  Coroutine.ForkResult awaitAny(Collection<? extends Command> commands)
  Coroutine.ForkResult awaitAny(Command... commands)
  Coroutine.ForkResult fork(Command... commands)
  Coroutine.ForkResult fork(Collection<? extends Command> commands)
  boolean isCancelOnForkFailure()
  void park()
  Scheduler scheduler()
  void setCancelOnForkFailure(boolean cancelOnForkFailure)
  void wait(Time duration)
  Coroutine.WaitResult waitUntil(BooleanSupplier condition)
  Coroutine.WaitResult waitUntil(BooleanSupplier condition, Time timeout)
  boolean yield()
```

### Trigger
```java
import org.wpilib.command3.Trigger;
  new Trigger(Scheduler scheduler, BooleanSupplier condition)
  new Trigger(BooleanSupplier condition)
  new Trigger(Scheduler scheduler, EventLoop loop, BooleanSupplier condition)
  Trigger and(BooleanSupplier trigger)
  Trigger debounce(Time duration)
  Trigger debounce(Time duration, Debouncer.DebounceType type)
  Trigger fallingEdge()
  boolean getAsBoolean()
  Trigger multiPress(int pressCount, Time duration)
  Trigger negate()
  Trigger onFalse(Command command)
  Trigger onTrue(Command command)
  Trigger or(BooleanSupplier trigger)
  Trigger retryWhileFalse(Command command)
  Trigger retryWhileTrue(Command command)
  Trigger risingEdge()
  Trigger toggleOnFalse(Command command)
  Trigger toggleOnTrue(Command command)
  void unbind()
  Trigger whileFalse(Command command)
  Trigger whileTrue(Command command)
```

### CommandGamepad（port 從 0 開始；另有省略的 EventLoop 版本）
```java
import org.wpilib.command3.button.CommandGamepad;
  new CommandGamepad(int port)
  new CommandGamepad(Gamepad gamepad)
  new CommandGamepad(Scheduler scheduler, int port)
  new CommandGamepad(Scheduler scheduler, Gamepad gamepad)
  Trigger back()
  Trigger button(int button)
  Trigger dpadDown()
  Trigger dpadLeft()
  Trigger dpadRight()
  Trigger dpadUp()
  Trigger faceDown()
  Trigger faceLeft()
  Trigger faceRight()
  Trigger faceUp()
  Gamepad getGamepad()
  CommandGenericHID getHID()
  double getLeftTrigger()
  double getLeftX()
  double getLeftY()
  double getRightTrigger()
  double getRightX()
  double getRightY()
  Trigger guide()
  Trigger leftBumper()
  Trigger leftPaddle1()
  Trigger leftPaddle2()
  Trigger leftStick()
  Trigger leftTrigger(double threshold)
  Trigger leftTrigger()
  Trigger rightBumper()
  Trigger rightPaddle1()
  Trigger rightPaddle2()
  Trigger rightStick()
  Trigger rightTrigger(double threshold)
  Trigger rightTrigger()
  Trigger start()
  Trigger touchpad()
```

### CommandGenericHID（用 gamepad.getHID() 取得）
```java
import org.wpilib.command3.button.CommandGenericHID;
  new CommandGenericHID(Scheduler scheduler, int port)
  new CommandGenericHID(Scheduler scheduler, GenericHID hid)
  new CommandGenericHID(GenericHID hid)
  new CommandGenericHID(int port)
  double getRawAxis(int axis)
  boolean isConnected()
  void setRumble(GenericHID.RumbleType type, double value)
```

### RobotModeTriggers
```java
import org.wpilib.command3.button.RobotModeTriggers;
  static Trigger autonomous()
  static Trigger disabled()
  static Trigger teleop()
  static Trigger utility()
```

### Scheduler
```java
import org.wpilib.command3.Scheduler;
  void cancel(Command command)
  void cancelAll()
  static Scheduler getDefault()
  List<Command> getRunningCommandsFor(Mechanism mechanism)
  boolean isRunning(Command command)
  void run()
  Scheduler.ScheduleResult schedule(Command command)
```

### OpMode 生命週期
```java
import org.wpilib.opmode.OpMode;
  void close()
  void disabledPeriodic()
  void end()
  void periodic()
  void start()
```

### RobotState／MatchState
```java
import org.wpilib.driverstation.RobotState;
  static boolean isAutonomous()
  static boolean isDisabled()
  static boolean isEnabled()
  static boolean isTeleop()
import org.wpilib.driverstation.MatchState;
  static Optional<Alliance> getAlliance()
  static double getMatchTime()
```

### REVLib：SparkMax
```java
import com.revrobotics.spark.SparkMax;
  new SparkMax(CANPort canPort, int deviceId, SparkLowLevel.MotorType type)
  REVLibError configure(SparkBaseConfig config, ResetMode resetMode, PersistMode persistMode)
  SparkAbsoluteEncoder getAbsoluteEncoder()
  SparkClosedLoopController getClosedLoopController()
  RelativeEncoder getEncoder()
  REVLibError getLastError()
  Signal<Double> getOutputCurrent()
  double getThrottle()
  void setThrottle(double throttle)
  void setVoltage(Voltage voltage)
  void setVoltage(double outputVolts)
  void stopMotor()
```

### REVLib：RelativeEncoder、Signal
```java
import com.revrobotics.RelativeEncoder;
  Signal<Double> getPosition()
  Signal<Double> getVelocity()
  REVLibError setPosition(double arg0)
import com.revrobotics.util.Signal;
  T get()
  T get(T defaultValue)
  boolean isValid()
```

單位：`import static org.wpilib.units.Units.Seconds;` 之後寫 `Seconds.of(1.5)`，取數值寫 `.in(Seconds)`。其他單位同理：`Volts`、`Rotations`、`RotationsPerSecond`、`Degrees`、`Meters`。

