# 維護者筆記

需要 JDK 25 和 Python 3。

```bash
python maintainer/build.py --all                    # 重打包、同步文件、跑全部測試
python maintainer/build.py --test --vendor 資料夾    # 只跑測試；資料夾放 REVLib／Phoenix 6 的 JAR，才會檢查廠商馬達範本
python maintainer/build.py --docs                   # 只重新產生規範書與 AI 規則檔（REV_JAR 可指定 REVLib）
```

| 檔案 | 作用 |
|---|---|
| `checker/v3check/V3Check.java` | 主流程：編譯、把錯誤翻成中文、豁免、報告、結束碼 |
| `checker/v3check/Project.java` | 判斷 WPILib 版本、找官方 API 與廠商 JAR、記錄「沒檢查到」 |
| `checker/v3check/Rules.java` | v3 架構規則 |
| `checker/v3check/Names.java`、`ApiLookup.java` | 改名對照表、`check api` |
| `checker/v3check/Install.java`、`Json.java`、`Launch.java` | 安裝、讀 vendordeps、舊版 Java 的提示 |
| `cases.py` | 固定題庫，三個 WPILib 版本各跑一次 |
| `env_test.py` | 版本、缺函式庫、壞掉的設定檔、找不到 JDK 等環境 |
| `exam.py` | 隨機專案＋隨機放一個錯誤 |
| `fuzz.py`、`oracle/Oracle.java` | 隨機亂寫流程，由官方排程器判斷有沒有出事 |
| `mutate.py`、`oracle/CompileOracle.java` | 隨機改壞程式，由官方編譯器判斷 |
| `behavior/` | 範本在官方排程器上的行為測試 |
| `spec.src.md`、`ai_rules.src.md`、`make_spec.py` | 規範書與 5 份 AI 規則檔的來源 |

## 改規則時
1. 先在 `cases.py` 加一題，確認現在真的抓不到，再改 `Rules.java`。
2. 隨機測試開發時用小的種子（小於 100000）。改完後換沒用過的大種子驗收，漏掉的如實記錄，不要只留好看的數字。
3. 「必改」只給一定出事的情況。看不準就用「請確認」，資訊不足就記到 `Project.gaps`，不可以安靜略過。

## 還沒做到
- `lib/` 的 API JAR 沒有自動產生腳本。作法是取官方標籤的 Java 原始碼，移除 `module-info.java`，跟 `project/.frc-v3/lib/README.md` 列出的替身類別一起用 `javac -proc:none -parameters` 編譯，再放進同版本的 `javacPlugin`。
- 沒有 Swerve、視覺定位、PathPlanner／Choreo 的 v3 範本。
- 沒有做「有工具包／沒工具包」的 AI 對照實驗（題目在規範書第十章）。
