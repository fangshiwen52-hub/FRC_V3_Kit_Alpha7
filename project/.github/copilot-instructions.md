# FRC 機器人專案規則（WPILib 2027 Alpha 7、Java 25、Commands v3）

一律用**繁體中文**回答，用白話說明。這份規則跟專案裡其他舊規則衝突時（例如 v2 範例、`SubsystemBase`、`periodic()` 寫法），以這份為準。

你的訓練資料大多是 Commands v2 和 2026 以前的 WPILib，在這個專案**都是錯的**。寫任何機器人程式之前，先讀 `.frc-v3/SPEC.md`（規則、v2→v3 對照、改名表、官方 API）。

## 每次都要做
1. 先讀要改的檔案，沿用現有的根套件、資料夾和命名。一次只做一個功能，只改這個功能需要的檔案。
2. **新增機構或馬達前先問隊員**：CAN ID、接哪個 CAN 埠、馬達與控制器型號、轉動方向、齒輪比、電流上限、行程範圍。沒得到答案就用明顯的待填常數並說清楚，不可以拿範本的示範數值當真的。
3. 不確定的類別或方法先查，不要猜：Windows 執行 `.frc-v3\check.bat api 類別名稱 [關鍵字]`（Mac、Linux 用 `sh .frc-v3/check.sh`）。
4. 新程式從 `.frc-v3/templates` 的範本改起。
5. 寫完執行 `.frc-v3\check.bat`，照「改法」修正，最多三輪；還不行就停下來說明。
   - `❌ 必改`：這次改到的檔案要修到 0。移植舊專案時，用 `--only 檔名` 只看正在改的檔案。
   - `⚠️ 請確認`：每一項都要處理，修正它，或告訴隊員為什麼可以保留。
   - `⬜ 沒檢查到`：不算通過，也**不可以為了讓它消失去改程式**，照「補救」做或告訴隊員。
6. 再執行 `gradlew compileJava --console=plain`。不能執行指令時，請使用者執行檢查並貼回結果。
7. 回報時分開寫「已檢查」和「還沒驗證」。沒執行過就不能說通過。

## 最容易犯的錯
- 不准出現 `edu.wpi.first.*`、`org.wpilib.command2.*`、`SubsystemBase`、`Commands.xxx`、`runOnce`、`addRequirements`，也不要在 `Mechanism` 裡寫 `periodic()`（v3 不會自動呼叫它）。
- 機構是 `implements Mechanism`；命令是 `run(coroutine -> ...)` 或 `runRepeatedly(...)`，最後要 `.named("機構.動作")`。
- 等待都寫在協程裡。迴圈（含 `for`、`do-while`）每一圈都要 `coroutine.yield()`；協程以外的地方不可以用迴圈等感測器，整台機器人會停住。
- 持續動作用 `fork`，會結束的才用 `await`。等待條件一律加逾時：`coroutine.waitUntil(() -> 條件, Seconds.of(秒數))`。
- 同一個機構一次只能跑一個命令：`awaitAll`、`parallel` 裡放兩個同機構的命令會讓程式中斷；`fork` 之後馬上 `await` 同機構的命令，前一個會被取消。
- 流程（`Command.noRequirements`）裡不要直接呼叫機構的馬達方法，要 `await` 或 `fork` 機構自己的命令，否則輸出會被預設指令蓋掉。
- 馬達收尾要寫兩處：命令本體最後一行（中途 `return` 前也要），加上 `.whenCanceled(...)`。不要靠 `try/finally`。每個機構都要有會停（或維持位置）的預設指令，內建 `idle()` 不會停馬達。
- 按鍵是 `CommandGamepad` 的 `faceDown/faceRight/faceLeft/faceUp`、`dpadUp/...`、`getRightTrigger()`；PWM 馬達在 `org.wpilib.drivers.motor.*`（如 `PWMSparkMax`、`PWMTalonFX`，**不是** `hardware.motor`）；時間是 `Seconds.of(0.5)`；Swerve 用 `ChassisVelocities`／`SwerveModuleVelocity`。
- OpMode 繼承範本的 `CommandOpMode`，綁定寫 `on(按鍵).onTrue(...)`，其他條件接在 `on(...)` 後面，例如 `on(按鍵).debounce(...)`。自動流程在 `start()` 排程、`end()` 取消。
- 會維持位置的機構，停用時目標要跟著目前位置（見範本 `Arm.java`），否則一啟用就會衝回舊目標。

## 不可以做
- 部署、改韌體、升降 WPILib 或廠商版本、擅自改 CAN ID／方向／電流上限。
- 為了消除錯誤而刪功能、用 `@SuppressWarnings` 關檢查、改動 `.frc-v3`。
- 自己決定豁免「必改」。`// v3ok:[規則] 理由` 只有隊員同意後才能加，而且要在回報中列出來。
