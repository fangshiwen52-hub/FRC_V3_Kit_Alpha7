@echo off
:: FRC Commands v3 檢查器入口（Windows 版）
:: 功能：自動尋找 WPILib 2027 Alpha 7 內建的 JDK 25 並執行 v3check.jar。
:: 用法：
::   .frc-v3\check.bat                        檢查目前機器人專案的全部 Java 檔
::   .frc-v3\check.bat api CommandGamepad     查詢 Alpha 7 類別的真實公開方法
::   .frc-v3\check.bat --help                 顯示進階參數（--root、--lib）
setlocal
chcp 65001 >nul
set "J="
for %%D in ("%PUBLIC%\wpilib\2027_alpha7\jdk" "%USERPROFILE%\wpilib\2027_alpha7\jdk" "%JAVA_HOME%") do (
  if not defined J if exist "%%~D\bin\javac.exe" (
    "%%~D\bin\javac.exe" -version 2>&1 | findstr /b /c:"javac 25" >nul && set "J=%%~D\bin\java.exe"
  )
)
if not defined J set "J=java"
"%J%" -jar "%~dp0v3check.jar" %*
exit /b %ERRORLEVEL%
