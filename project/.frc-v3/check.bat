@echo off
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
