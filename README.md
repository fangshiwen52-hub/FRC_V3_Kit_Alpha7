# FRC Commands v3 工具包（WPILib 2027）

協助 AI（Claude Code、Cursor、Codex、Gemini、Copilot、網頁 AI）寫 **WPILib 2027 Commands v3（Java 25）** 機器人程式，並用真正的 Java 編譯器和官方外掛檢查寫出來的結果。

它能抓出大部分的 v2 舊寫法和架構錯誤，但**不能保證程式一定正確**。上機前仍然要建置、模擬、架高輪子低速測試。

> 一般隊員只需要 `project/`，不用理會 `maintainer/`。快速入門請看 [先讀我.md](先讀我.md)。

## 安裝或更新

在終端機進入這個工具包的 `project` 資料夾，執行：

- Windows：`.frc-v3\check.bat install C:\路徑\你的機器人專案`
- macOS／Linux：`sh .frc-v3/check.sh install /路徑/你的機器人專案`

只用一種 AI 時，後面加上名稱（`claude`、`agents`、`gemini`、`copilot`、`cursor`），例如 `... install C:\robot claude`。

安裝程式會備份舊的 `.frc-v3`；原本就有的 `CLAUDE.md` 等檔案，只在最前面加一段有標記的規則，其他內容不動。它不會改你的 Java 程式。

想手動安裝，就把 `project/` 裡的 `.frc-v3` 和你用的 AI 規則檔複製到機器人專案根目錄（跟 `build.gradle` 同一層）。開頭有點的資料夾在 Windows 要開啟「檢視 → 顯示 → 隱藏的項目」才看得到。

| AI | 規則檔 |
|---|---|
| Claude Code | `CLAUDE.md` |
| Codex 與其他代理 | `AGENTS.md` |
| Gemini／Antigravity | `GEMINI.md` |
| GitHub Copilot | `.github/copilot-instructions.md` |
| Cursor | `.cursor/rules/frc-v3.mdc` |
| 網頁版 AI | 直接上傳 [`FRC_Commands_v3_開發規範書_Alpha7.md`](FRC_Commands_v3_開發規範書_Alpha7.md) |

**從舊版更新的人**：專案裡如果已經複製過舊的 `CommandOpMode.java`、`Arm.java`，請換成新範本。舊版有「停用時碰到按鍵，一啟用機構就會動」的問題，檢查器會提醒。

## 使用

| 指令（Windows） | 作用 |
|---|---|
| `.frc-v3\check.bat` | 檢查整個專案 |
| `.frc-v3\check.bat --only Intake` | 只列出檔名含 Intake 的檔案，移植舊專案時用 |
| `.frc-v3\check.bat api CommandGamepad trigger` | 查類別真正有的方法與欄位 |
| `.frc-v3\check.bat --help` | 全部選項 |

Mac、Linux 把 `.frc-v3\check.bat` 換成 `sh .frc-v3/check.sh`。

| 標示 | 意義 |
|---|---|
| `❌ 必改` | 不能編譯，或執行時一定出事 |
| `⚠️ 請確認` | 很可能有問題。每一項都要看過；刻意這樣寫就加 `// v3ok:[規則] 理由` |
| `💡 提醒` | 特定情況才會出事，例如等待沒有逾時 |
| `⬜ 沒檢查到` | 缺函式庫、版本不同等。**不算通過**，照「補救」做，不要為了讓它消失去改程式 |
| `🔕 已豁免` | 有人寫了 `v3ok`，會一直列出來 |

結束碼：`0` 完整通過、`1` 有必改、`2` 有東西沒檢查到、`3` 環境問題。自動化時只有 `0` 算通過。

## 支援版本

檢查器會讀 `build.gradle`，自動換成對應的官方 API。內附 2027.0.0-alpha-7、2027.0.0-alpha-8、2027.1-1 Beta；其他版本會用電腦上安裝的那一版，找不到就明說沒檢查到。

## 測試結果（2026-12-29，工具包 2.0.0）

| 測試 | 考官 | 結果 |
|---|---|---|
| 固定題庫 | 事先寫好的答案 | 錯誤題 111／111、正確題 45／45 |
| 範本行為測試 | 官方排程器 | 三個 WPILib 版本各 26／26 |
| 環境測試 | 事先寫好的答案 | 36／36 |
| 隨機放錯（1820 個專案，38 種錯誤） | 事先寫好的答案 | 抓到 1520／1520，300 個正確專案誤報 0 |
| 隨機亂寫（3000 題） | **官方排程器**實際執行 | 1961 題出事，1957 題事先講對原因 |
| 隨機改壞（2000 題） | **官方編譯器** | 1912 題編譯不過，1911 題報必改，剩 1 題列為沒檢查到；誤報 0 |
| 公開的隊伍專案（3 個，約 2.2 萬行） | 人工確認 | 必改 0；因為缺廠商函式庫，有部分沒檢查 |

隨機測試用的是開發時沒看過的種子，數字是第一次跑的結果。題型仍然是我們設計的，不代表所有錯誤都抓得到。

**已知抓不到的**：動作順序之類的邏輯錯誤（先送料再加速）、數值合不合理、感測器裝反、要看執行當下條件才知道的搶機構。

**還沒驗證的**：實機、模擬器、Gradle 正式建置、原生 macOS／Linux 實機，以及完整的「有／無工具包」AI 對照實驗。

> **Windows 補充實測**：已於 Windows 本機以 `cmd.exe` 實測新版 `check.bat`（含 `install`、缺函式庫回傳 `2`、缺少 Commands v3 偵測）、`CtreMotor.java` 搭配 Phoenix 6 `26.70.0-alpha-2` 編譯，以及 `build.py --all --vendor`（含 REVLib `2027.0.0-alpha-9`）全數通過。

## 資料夾

| 路徑 | 內容 |
|---|---|
| `project/.frc-v3/SPEC.md` | 給能讀檔案的 AI 用的精簡規範書，範本只列路徑 |
| `project/.frc-v3/templates/` | 標準範本，不會被編譯進機器人 |
| `project/.frc-v3/v3check.jar`、`lib/` | 檢查器與官方 API；授權見 `lib/licenses/` |
| `maintainer/` | 檢查器原始碼、題庫、隨機出題機、測試（見 [maintainer/README.md](maintainer/README.md)） |

## 授權

`lib/` 裡的官方內容：WPILib 為 BSD 三條款，EJML、QuickBuffers 為 Apache 2.0，授權全文在 `project/.frc-v3/lib/licenses/`。工具包自己的程式還沒有選定授權。
