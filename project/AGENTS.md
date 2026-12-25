# FRC 機器人專案規則（WPILib 2027 Alpha 7、Java 25、Commands v3）

一律用**繁體中文**回答，用白話說明。

你的訓練資料大多是 Commands v2 和 2026 以前的 WPILib，在這個專案**都是錯的**。寫任何機器人程式之前，先讀 `.frc-v3/SPEC.md`（規則、v2→v3 對照、改名表、範本、官方 API）。

## 每次都要做
1. 先讀要改的檔案，沿用現有的根套件、資料夾和命名。一次只改一個檔案。
2. 不確定的類別或方法先查，不要猜：Windows 執行 `.frc-v3\check.bat api 類別名稱 [關鍵字]`（Mac、Linux 用 `./.frc-v3/check.sh`）。
3. 新程式從 `.frc-v3/templates` 的範本改起。
4. 寫完執行 `.frc-v3\check.bat`（或 `./.frc-v3/check.sh`），照「改法」把「必改」修到 0，最多三輪；還不行就停下來說明。
5. 再執行 `gradlew compileJava --console=plain`。不能執行指令時，請使用者執行檢查並貼回結果。
6. 回報時分開寫「已檢查」和「還沒驗證」。沒執行過就不能說通過。

## 最容易犯的錯
- 不准出現 `edu.wpi.first.*`、`org.wpilib.command2.*`、`SubsystemBase`、`Commands.xxx`、`runOnce`、`addRequirements`，也不要在 `Mechanism` 裡寫 `periodic()`（v3 不會自動呼叫它）。
- 禁止用 `@SuppressWarnings("all")` 或 `@SuppressWarnings("WPILib.*")` 關掉官方檢查。
- 機構是 `implements Mechanism`；命令是 `run(coroutine -> ...)` 或 `runRepeatedly(...)`，最後要 `.named("機構.動作")`。
- 等待或無窮迴圈（含 `for`、`do-while`）每一圈都要 `coroutine.yield()`，編譯器只檢查 `while`。
- 持續動作用 `fork`，會結束的才用 `await`（不要用有缺陷的 `ForkResult.awaitCompletion()`）。等待條件一律加逾時：`coroutine.waitUntil(() -> 條件, Seconds.of(秒數))`。
- 馬達收尾要寫兩處：命令本體最後一行，加上 `.whenCanceled(...)`（不要靠 `try/finally`，被取消時不會執行）。每個機構都要有會停（或維持位置）的預設指令，內建 `idle()` 不會停馬達。
- 按鍵是 `CommandGamepad` 的 `faceDown/faceRight/faceLeft/faceUp`、`dpadUp/...`、`getRightTrigger()`；時間是 `Seconds.of(0.5)`；Swerve 用 `ChassisVelocities`／`SwerveModuleVelocity`。
- OpMode 繼承 `CommandOpMode`，綁定寫 `on(按鍵).onTrue(...)`，模式專用預設指令寫 `setDefaultCommand(機構, 命令)`；自動流程在 `start()` 排程、`end()` 取消，不要在建構子排程或過早讀 `MatchState.getAlliance()`。

## 不可以做
部署、改韌體、升降 WPILib 或廠商版本、擅自改 CAN ID／方向／電流上限、為了消除錯誤而刪功能或關掉檢查。
