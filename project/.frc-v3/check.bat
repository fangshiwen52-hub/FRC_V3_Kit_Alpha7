@echo off
rem FRC Commands v3 checker (Windows). Keep this file ASCII only: cmd.exe can misread labels when a batch file has multibyte text.
rem   .frc-v3\check.bat   .frc-v3\check.bat api CommandGamepad   .frc-v3\check.bat --help
setlocal
set "OLDCP="
for /f "tokens=2 delims=:" %%C in ('chcp') do set "OLDCP=%%C"
if defined OLDCP set "OLDCP=%OLDCP: =%"
if defined OLDCP set "OLDCP=%OLDCP:.=%"
chcp 65001 >nul
set "J="
call :try "%JAVA_HOME%"
for /d %%W in ("%PUBLIC%\wpilib\*") do call :try "%%~W\jdk"
for /d %%W in ("%USERPROFILE%\wpilib\*") do call :try "%%~W\jdk"
if defined J goto run
where java >nul 2>nul
if not errorlevel 1 set "J=java"
if defined J goto run
type "%~dp0lib\no-java.txt"
set "RC=3"
goto done
:run
"%J%" -jar "%~dp0v3check.jar" %*
set "RC=%ERRORLEVEL%"
:done
if defined OLDCP chcp %OLDCP% >nul
exit /b %RC%

:try
if defined J exit /b 0
if "%~1"=="" exit /b 0
if not exist "%~1\bin\javac.exe" exit /b 0
"%~1\bin\javac.exe" -version 2>&1 | findstr /b /c:"javac 25" >nul && set "J=%~1\bin\java.exe"
exit /b 0
