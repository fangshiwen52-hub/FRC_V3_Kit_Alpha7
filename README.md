# FRC Commands v3 工具包（WPILib 2027 Alpha 7）

讓任何 AI（Claude Code、Cursor、Codex、Gemini、Copilot、網頁 AI）都能寫出正確的 **WPILib 2027 Commands v3（Java 25）** 機器人程式，而且寫完能自己用真實編譯器檢查並修正。

> **如果你是一般隊員（只想拿來開發機器人）**：只需要把 `project/` 裡的內容複製到你的機器人專案即可，不用理會 `maintainer/`。
> **快速入門**請看本頁下方或 [先讀我.md](先讀我.md)。

---

## 一、快速開始（隊員用，只需做一次）

1. 如果機器人專案裡有舊的 `.frc-v3`，先移到專案外備份。
2. 打開 [`project/`](project/) 資料夾，把裡面的 `.frc-v3` 資料夾和你使用的 AI 規則檔複製到**機器人專案根目錄**（跟 `build.gradle` 同一層）：

   | 你使用的 AI | 要複製的規則檔 |
   |---|---|
   | Claude Code | `project/CLAUDE.md` |
   | Codex / 通用代理 | `project/AGENTS.md` |
   | Gemini / Antigravity | `project/GEMINI.md` |
   | GitHub Copilot | `project/.github/copilot-instructions.md` |
   | Cursor | `project/.cursor/rules/frc-v3.mdc` |
   | 網頁版 AI（ChatGPT / Claude / Gemini） | 直接上傳根目錄的 [`FRC_Commands_v3_開發規範書_Alpha7.md`](FRC_Commands_v3_開發規範書_Alpha7.md) |

   > 註：`.frc-v3`、`.github`、`.cursor` 開頭有點，Windows 檔案總管看不到時請開啟「檢視 → 顯示 → 隱藏的項目」。

3. 在機器人專案的終端機執行檢查器，看到中文報告就代表安裝成功（會自動找 WPILib 內建的 JDK 25）：
   - Windows：`.frc-v3\check.bat`
   - macOS / Linux：`./.frc-v3/check.sh`
   - 查詢 Alpha 7 真實 API（不靠 AI 猜）：`.frc-v3\check.bat api CommandGamepad trigger`

### 看懂檢查報告
| 標示 | 意義 |
|---|---|
| `❌ 必改` | 編譯不會過，或上機一定出問題（必須修到 0） |
| `⚠️ 請確認` | 高風險寫法；確定刻意這樣寫，就在那一行（或上一行純註解）加上 `// v3ok: 原因` |
| `💡 提醒` | 特定情境會踩雷（例如 `waitUntil` 沒設逾時） |
| `⬜ 沒檢查到` | 本機找不到廠商 JAR，先跑一次 `gradlew build` 讓 Gradle 下載 |

---

## 二、完整資料夾與檔案導覽（每個檔案在幹嘛）

### 根目錄
| 檔案 / 資料夾 | 用途說明 |
|---|---|
| [`README.md`](README.md) | 本頁：完整介紹、安裝教學與所有檔案功能總覽（GitHub 首頁顯示） |
| [`先讀我.md`](先讀我.md) | 精簡版隊員快速安裝與使用指南 |
| [`FRC_Commands_v3_開發規範書_Alpha7.md`](FRC_Commands_v3_開發規範書_Alpha7.md) | 完整開發規範書（與 `project/.frc-v3/SPEC.md` 內容一致，方便直接拖進網頁版 AI 上傳） |
| [`project/`](project/) | **給機器人專案安裝的成品區**（隊員只複製這裡面的東西） |
| [`maintainer/`](maintainer/) | **維護與驗證工具區**（檢查器原始碼、測試題庫、排程器行為測試、自動打包腳本） |

---

### `project/`（複製到機器人專案根目錄的內容）
| 路徑 | 用途說明 |
|---|---|
| `project/CLAUDE.md`、`AGENTS.md`、`GEMINI.md` | 給 Claude Code、Codex、Gemini 自動讀取的 v3 規則檔（內容完全同步） |
| `project/.github/copilot-instructions.md` | 給 GitHub Copilot 自動讀取的 v3 規則檔 |
| `project/.cursor/rules/frc-v3.mdc` | 給 Cursor 自動讀取的 v3 規則檔 |
| [`project/.frc-v3/check.bat`](project/.frc-v3/check.bat) | **Windows 檢查器入口**：自動尋找 WPILib 內建 JDK 25 並執行 `v3check.jar` |
| [`project/.frc-v3/check.sh`](project/.frc-v3/check.sh) | **macOS / Linux 檢查器入口**：自動尋找 JDK 25 並執行 `v3check.jar` |
| `project/.frc-v3/v3check.jar` | 編譯好的檢查器執行檔（內含 WPILib 官方 `WPILibJavacPlugin` 與自訂 v3 規則） |
| [`project/.frc-v3/SPEC.md`](project/.frc-v3/SPEC.md) | 給 IDE / CLI AI 讀取的完整開發規範書（紅線、v2→v3 對照、改名表、範本、官方 API 附錄） |
| `project/.frc-v3/lib/wpilib-2027.0.0-alpha-7-api.jar` | 官方 WPILib 2027 Alpha 7 API 型別索引檔（僅供檢查器比對型別，勿加入專案依賴） |
| [`project/.frc-v3/lib/README.md`](project/.frc-v3/lib/README.md) | 說明 `lib/` 內的官方 API JAR 來源、授權，以及如何手動放入 `vendor/` 廠商 JAR |

#### `project/.frc-v3/templates/`（標準 v3 參考範本，不會被直接編譯進機器人）
| 範本檔案 | 示範重點 |
|---|---|
| [`Robot.java`](project/.frc-v3/templates/first/robot/Robot.java) | 機器人主體：每個機構只在這裡 `new` 一次，並在 `robotPeriodic()` 呼叫一次 `Scheduler.getDefault().run()` |
| [`hardware/Motor.java`](project/.frc-v3/templates/first/robot/hardware/Motor.java) | 統一馬達介面（電壓、轉速 rps、位置 rot），讓機構程式與馬達廠商解耦 |
| [`hardware/RevMotor.java`](project/.frc-v3/templates/first/robot/hardware/RevMotor.java) | REV SPARK MAX（REVLib 2027 Alpha 7）封裝範例，示範 `CANPort`、`Signal.get(0.0)` 與自行換算轉速 |
| [`hardware/CtreMotor.java`](project/.frc-v3/templates/first/robot/hardware/CtreMotor.java) | CTRE TalonFX（Phoenix 6 `26.70.0-alpha-2`）免授權控制封裝範例 |
| [`mechanisms/Roller.java`](project/.frc-v3/templates/first/robot/mechanisms/Roller.java) | 單馬達滾輪（Intake/Feeder/Indexer），示範「持續動作」與「定時動作兩處收尾」差別 |
| [`mechanisms/Flywheel.java`](project/.frc-v3/templates/first/robot/mechanisms/Flywheel.java) | 飛輪機構，示範「是否到速」寫成不占用機構的查詢方法，避免和加速命令互搶 |
| [`mechanisms/Arm.java`](project/.frc-v3/templates/first/robot/mechanisms/Arm.java) | 受重力影響的手臂，示範用 `hold()` 當預設指令維持位置與帶逾時的 `waitUntil` |
| [`mechanisms/Drive.java`](project/.frc-v3/templates/first/robot/mechanisms/Drive.java) | 坦克底盤，示範用 `DoubleSupplier` 傳入搖桿值、死區與安全電壓上限 |
| [`routines/ScoreRoutines.java`](project/.frc-v3/templates/first/robot/routines/ScoreRoutines.java) | 跨機構流程（射擊、吸球），示範 `fork`、`waitUntil`、`await`、`park` 的正確分工 |
| [`opmodes/CommandOpMode.java`](project/.frc-v3/templates/first/robot/opmodes/CommandOpMode.java) | 所有 OpMode 的共同底層：透過 `on(...)` 與 `setDefaultCommand(...)` 在離開模式時自動解綁與還原預設指令 |
| [`opmodes/DriverTeleop.java`](project/.frc-v3/templates/first/robot/opmodes/DriverTeleop.java) | 手動模式範例：按住、單擊、不占用機構指令與模式專用底盤預設指令 |
| [`opmodes/DriveAndShootAuto.java`](project/.frc-v3/templates/first/robot/opmodes/DriveAndShootAuto.java) | 自動模式範例：建構子組裝流程，在 `start()` 排程、`end()` 取消 |

---

### `maintainer/`（工具包維護者用）
| 路徑 | 用途說明 |
|---|---|
| [`maintainer/build.py`](maintainer/build.py) | **跨平台總控腳本**：一鍵重打包 `v3check.jar`、同步規範書與 5 份 AI 規則檔、執行全部測試（`python maintainer/build.py --all`） |
| [`maintainer/build.sh`](maintainer/build.sh) | Linux / macOS / Git Bash 用的輕量打包腳本 |
| [`maintainer/jdk.py`](maintainer/jdk.py) | 共用模組：跨平台自動尋找本機 JDK 25（優先偵測 WPILib 2027 Alpha 7 內建 JDK） |
| [`maintainer/checker/v3check/Launch.java`](maintainer/checker/v3check/Launch.java) | JAR 啟動入口（以 Java 8 位元組碼編譯，當使用者 Java 版本過舊時能印出看得懂的中文提示） |
| [`maintainer/checker/v3check/V3Check.java`](maintainer/checker/v3check/V3Check.java) | **檢查器主引擎**：掛載 JDK 25 編譯器與官方外掛、翻譯編譯錯誤、執行 AST 資料流與 v3 架構規則 |
| [`maintainer/checker/v3check/Names.java`](maintainer/checker/v3check/Names.java) | 名稱索引與 2026→2027／v2→v3 改名對照表（含模糊比對相近方法名） |
| [`maintainer/checker/v3check/ApiLookup.java`](maintainer/checker/v3check/ApiLookup.java) | `check api 類別 [關鍵字]` 查詢功能，從真實官方與廠商 JAR 列出公開簽名 |
| [`maintainer/cases.py`](maintainer/cases.py) | **106 題正反測試題庫**（76 題錯誤題＋30 題正確題，支援多執行緒平行測試） |
| [`maintainer/behavior/org/wpilib/command3/TemplateBehavior.java`](maintainer/behavior/org/wpilib/command3/TemplateBehavior.java) | **官方排程器行為測試**：不用硬體，用模擬馬達實際跑 15 項情境（含飛輪／手臂卡住與 OpMode 重複啟用） |
| [`maintainer/snippets/Snippets.java`](maintainer/snippets/Snippets.java) | **規範書對照表編譯驗證**：確保規範書裡每個 v3 寫法都能真的通過編譯 |
| [`maintainer/spec.src.md`](maintainer/spec.src.md) | 規範書原始檔（`{{api}}` 與 `{{範本}}` 由腳本自動帶入） |
| [`maintainer/ai_rules.src.md`](maintainer/ai_rules.src.md) | 5 份 AI 規則檔的單一來源，修改這裡就會同步更新全部 AI 規則檔 |
| [`maintainer/make_spec.py`](maintainer/make_spec.py) | 規範書與 AI 規則檔產生器（自動保留 REVLib API 附錄並同步所有規則檔） |
| [`maintainer/README.md`](maintainer/README.md) | 維護者速查筆記 |

---

## 三、維護與驗證指令

```bash
# 重新打包 v3check.jar + 同步規範書與 5 份 AI 規則檔 + 執行全套測試
python maintainer/build.py --all

# 只執行全套測試（對照表編譯、15 項排程器行為測試、範本自檢、106 題題庫）
python maintainer/build.py --test

# 只同步規範書與 5 份 AI 規則檔
python maintainer/build.py --docs
```

> 本工具包鎖定 **WPILib 2027.0.0-alpha-7**（Java 25）。「必改 0」代表語法與已知的 v3 陷阱沒有問題；正式上機前仍必須通過 `gradlew build`、模擬器測試與架高輪子低速實測。
