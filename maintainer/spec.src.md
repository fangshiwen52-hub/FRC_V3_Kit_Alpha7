# FRC WPILib Commands v3 開發規範書（2027 Alpha 7 版）

**版本**：WPILib 2027.0.0-alpha-7、Java 25、Commands v3。廠商：REVLib 2027.0.0-alpha-7、Phoenix 6 26.70.0-alpha-2。
**依據**：官方 v2027.0.0-alpha-7 原始碼、官方編譯外掛，以及用官方排程器實際執行的結果。
**用途**：給 AI 讀，讓它寫出 v3 程式，不受訓練資料裡的 v2 影響。人也可以當教材看。

---

## 一、執行計畫

### 階段一：安裝（一次）
- [ ] 把 `.frc-v3` 資料夾和你使用的 AI 規則檔放進專案根目錄（跟 `build.gradle` 同一層）。
- [ ] `vendordeps` 只留 Commands v3。官方規定 v2 和 v3 不能同時安裝。
- [ ] 執行 `.frc-v3\check.bat`，確認看得到中文報告。
- [ ] 推上 Git，隊員 Pull 後就有同一套規則。

### 階段二：移植 v2 程式
- [ ] 一次只移植一個機構，順序是：馬達設定 → 機構 → 預設指令 → 按鍵 → 自動流程。
- [ ] 每改完一個檔案就執行檢查器，「必改」歸零才進行下一個。

### 階段三：驗收
- [ ] 檢查器「必改 0」。
- [ ] `gradlew build` 成功。
- [ ] 模擬器測過按下、放開、停用再啟用。
- [ ] 上機：架高輪子、低輸出、有人手放在停用鍵上。

---

## 二、AI 工作流程（必須照做）

1. **先讀再寫**。讀要改的檔案和它用到的機構，沿用專案現有的根套件（`first.robot` 或 `frc.robot`）、資料夾和命名。
2. **不確定就查，不要猜**。執行 `.frc-v3\check.bat api 類別名稱 [關鍵字]` 會列出 Alpha 7 真正有的方法。不能執行指令時看附錄 A；附錄沒有的，直接說「不確定，需要查證」。
3. **只改需要改的地方**。一次處理一個檔案，不順手重寫其他檔案，不更動 CAN ID、馬達方向、電流上限。
4. **寫完就檢查**。執行 `.frc-v3\check.bat`，照「改法」修正「必改」，最多三輪。三輪還沒好就停下來說明卡在哪裡，不要關掉檢查或刪掉功能來消除錯誤。
5. **誠實回報**。用白話列出改了什麼、為什麼，並分開寫「已檢查」和「還沒驗證」。沒執行過的事不能說已通過。
6. **教學說明**。最後用三點以內解釋：哪裡用 `fork`、哪裡用 `await`、機構由誰占用。

**不可以做**：自動部署（deploy）、改韌體、升級或降級 WPILib 與廠商函式庫。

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

依官方 Alpha 7 原始碼與排程器實測整理。檢查器抓得到大部分，但寫的時候就要避開。

| 陷阱 | 會發生什麼 | 正確做法 |
|---|---|---|
| `for`、`do-while` 迴圈沒有讓出 | 整台機器人卡死。官方編譯器**只檢查 `while`** | 每一圈都會執行到的地方寫 `coroutine.yield()` |
| `yield` 只寫在 `if` 裡 | 條件不成立時卡死 | 移到迴圈最後一行 |
| `while(true)` 裡只有 `await` 或 `waitUntil` | 條件已成立時完全不讓出，卡死 | 迴圈最後加一行 `coroutine.yield()` |
| `await` 永不結束的命令（`runRepeatedly`、`idle`） | 後面的程式永遠不執行 | 用 `fork`，或加 `.withTimeout(...)` |
| `fork(飛輪轉動)` 後 `await(等飛輪到速的命令)` | 兩個都占用飛輪，加速被取消，流程永遠卡住 | 「是否到速」寫成查詢方法，用 `waitUntil(() -> flywheel.isAtSpeed(...), 逾時)` |
| 只用 `.whenCanceled(停止)` 收尾 | 只有被取消時才執行。自然結束時**馬達繼續轉** | 命令本體最後一行也要停，兩邊都寫 |
| 用 `try/finally` 收尾 | 被取消時 `finally` **不會執行** | 用 `.whenCanceled(...)` |
| 沒設預設指令，或用內建 `idle()` | `idle()` 只占住機構，**不會停馬達** | 自己寫 `stop()` 當預設指令；重力機構改成維持位置 |
| `Mechanism` 裡寫 `periodic()` | v3 沒有 `periodic()`，編譯會過但**永遠不會執行** | 搬到 `Robot.robotPeriodic()` 呼叫，或改成命令 |
| `fork`、`await` 搶不到機構（對方優先權較高） | **整個流程直接被取消**，後面不執行 | 流程中的機構不要讓高優先權命令占用 |
| `drive(-driver.getLeftY())` | 只讀一次搖桿，之後推了沒反應 | 傳 `() -> -driver.getLeftY()`，參數型別 `DoubleSupplier` |
| OpMode 停用再啟用／切換模式 | 舊綁定不會消失（按一次觸發兩次、`toggleOnTrue` 關不掉）；手動模式改過的預設指令會殘留到自動模式 | 繼承範本的 `CommandOpMode`，綁定寫 `on(按鍵).onTrue(...)`（`debounce` 等要包在 `on(...)` 裡面），模式專用預設指令寫 `setDefaultCommand(機構, 命令)` |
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

以下程式都通過官方編譯器，並用模擬馬達執行過 15 項行為測試（含飛輪卡住、手臂卡住、重複啟用、模式切換還原預設指令）。數值都是示範，要換成自己機器人的。

### 7.1 機構：滾輪（Intake、Feeder、Indexer 都適用）
```java
{{mechanisms/Roller.java}}
```

### 7.2 機構：飛輪（查詢方法不占用機構）
```java
{{mechanisms/Flywheel.java}}
```

### 7.3 機構：受重力影響的手臂（結束後維持位置）
```java
{{mechanisms/Arm.java}}
```

### 7.4 機構：底盤（搖桿用 DoubleSupplier）
```java
{{mechanisms/Drive.java}}
```

### 7.5 跨機構流程
```java
{{routines/ScoreRoutines.java}}
```

### 7.6 OpMode 共同底層
```java
{{opmodes/CommandOpMode.java}}
```

### 7.7 手動模式與按鍵
```java
{{opmodes/DriverTeleop.java}}
```

### 7.8 自動模式
```java
{{opmodes/DriveAndShootAuto.java}}
```

### 7.9 機器人本體
```java
{{Robot.java}}
```

---

## 八、廠商馬達

範本用 `Motor` 介面隔開廠商，機構程式不用管是哪一家。**已經有自己馬達寫法的專案照舊即可，不必改成這個介面。**

```java
{{hardware/Motor.java}}
```

### 8.1 REV（SPARK MAX／Flex）
已用正式的 REVLib 2027.0.0-alpha-7 編譯通過，未上機。跟 2026 不同的地方：
- 建構子第一個參數是 `CANPort`，例如 `new SparkMax(CANPort.CAN_S0, 3, MotorType.kBrushless)`。
- 讀取感測值回傳 `Signal`，要再 `.get(0.0)`（帶預設值避免開機尚未收到訊號時回傳 `null`）：`motor.getEncoder().getVelocity().get(0.0)`。
- `ResetMode`、`PersistMode` 移到 `com.revrobotics` 套件。
- 沒有 `positionConversionFactor`、`velocityConversionFactor` 了，換算要自己寫。

```java
{{hardware/RevMotor.java}}
```

### 8.2 CTRE（TalonFX）
已用正式的 Phoenix 6 `26.70.0-alpha-2` JAR 編譯通過，未上機。
- CTRE 產生的底盤類別是 v2（`implements Subsystem`），要改成 `implements Mechanism`，並移除 `periodic()`，把裡面的事搬到 `robotPeriodic()`。

```java
{{hardware/CtreMotor.java}}
```

---

## 九、升級注意

- 官方已在 2026-12-17 發布 `2027.1-1.0-beta`。CTRE 在官方相容表註明 **Alpha 版已不再支援**，正式賽季前一定要升級。
- 已確認會變的地方：新增 `.whenExited(...)`（自然結束和取消都會執行）；`Trigger.unbind()` 不再公開，`CommandOpMode` 要跟著改；`awaitCompletion()` 的缺陷已修正。
- 升級時整包工具要一起換，不能用這一版檢查 Beta 專案。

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

{{api}}
