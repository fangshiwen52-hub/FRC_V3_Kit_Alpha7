# 維護說明（需要 JDK 25、Python 3）

| 檔案 | 用途 |
|---|---|
| `build.py` | 跨平台建置與驗證腳本（Windows / macOS / Linux 皆可），會自動尋找 WPILib 內建 JDK 25 |
| `jdk.py` | 共用工具：自動偵測本機 JDK 25 |
| `checker/` | 檢查器原始碼，`build.py`（或 `build.sh`）重新打包 |
| `cases.py` | 錯誤／正確題庫（支援平行執行）。AI 出現新錯誤時，先在這裡加一題，確認檢查器漏掉，再改檢查器 |
| `behavior/` | 用官方排程器＋模擬馬達測範本 |
| `snippets/` | 規範書對照表的每個寫法，確認都能編譯 |
| `spec.src.md`、`ai_rules.src.md`、`make_spec.py` | 規範書與 5 份 AI 規則檔的單一來源，改規範或規則請改這裡再重新產生 |

## 常用維護指令
- 重新打包 `v3check.jar`、同步規範書與 AI 規則檔，並執行全部測試：
  `python maintainer/build.py --all`
- 只執行全部測試（對照表編譯、排程器行為測試、範本自檢、題庫）：
  `python maintainer/build.py --test`
- 只同步規範書與 5 份 AI 規則檔：
  `python maintainer/build.py --docs`

官方 API JAR 的來源是 allwpilib 標籤 `v2027.0.0-alpha-7`。升級到新版時要重新產生 API JAR、以 `--plugin` 更新官方 `javacPlugin` 並重跑全部測試，不能只改版本文字。
