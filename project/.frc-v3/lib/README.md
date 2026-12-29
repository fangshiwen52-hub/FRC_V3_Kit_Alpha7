# lib 資料夾

- `wpilib-*-api.jar`：從官方原始碼編譯，**只給檢查器比對型別，不要放進機器人專案的依賴，也不能拿來執行機器人程式**。檢查器會依 `build.gradle` 的版本自動選一個。

  | 檔案 | 官方原始碼 |
  |---|---|
  | `wpilib-2027.0.0-alpha-7-api.jar` | allwpilib 標籤 `v2027.0.0-alpha-7`（commit 83df3ee） |
  | `wpilib-2027.0.0-alpha-8-api.jar` | 標籤 `v2027.0.0-alpha-8` |
  | `wpilib-2027.1-1.1-beta-api.jar` | 標籤 `v2027.1-1.1-beta`（跟 `v2027.1-1.0-beta` 是同一個 commit 3a04a91） |

  內含對應版本的官方編譯外掛，以及少量替身類別（JSON 註解、EJML 單精度類別；Alpha 7、8 另有 Epilogue）。OpenCV 沒有包含。
- `vendor/`：檢查器找不到廠商 JAR 時，把 REVLib 或 Phoenix 6 的 Java JAR 放這裡。更新工具包時會保留。請不要把廠商 JAR 上傳到公開的 GitHub。
- `licenses/`：WPILib 是 BSD 三條款；EJML、QuickBuffers 是 Apache 2.0。
