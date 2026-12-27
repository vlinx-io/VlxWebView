@echo off
rem Manual test wizard (Windows): compiles the Java modules and opens the wizard window
rem to guide you step by step through the four manual test items.
rem
rem   tools\manual-test.cmd            Launch the wizard
rem   tools\manual-test.cmd --smoke    Smoke check: verify the wizard runs and exit automatically
rem
rem Test reports are saved under %USERPROFILE%\Temp\vlx-webview-manual-test\.
rem Must be run in an interactive desktop session; SSH sessions have no desktop and cannot open windows.
setlocal EnableExtensions DisableDelayedExpansion
chcp 65001 >nul

set "ROOT=%~dp0.."
for %%I in ("%ROOT%") do set "ROOT=%%~fI"
set "HOST=%VLXWEBVIEW_HOST%"
if not defined VLXWEBVIEW_HOST set "HOST=%ROOT%\native\host\build\Release\vlxhost.exe"

set "JAVA=java"
if defined JAVA_HOME set "JAVA=%JAVA_HOME%\bin\java.exe"
if defined JAVA_HOME if not exist "%JAVA%" (
  echo Java executable not found in JAVA_HOME: "%JAVA%"
  exit /b 2
)

if not exist "%HOST%" (
  echo Host executable not found: "%HOST%"
  echo Build the native host first; see docs\testing.md.
  exit /b 2
)

cd /d "%ROOT%\java"
if errorlevel 1 exit /b %ERRORLEVEL%
echo Compiling Java modules...
start "" /belownormal /wait /b "%ComSpec%" /d /c mvn -q -o -T 1 -pl vlx-webview-core,vlx-webview-swing -am compile
if errorlevel 1 exit /b %ERRORLEVEL%

rem The wizard closes only the instances it creates and does not terminate other host processes.

set "CP=vlx-webview-core\target\classes;vlx-webview-swing\target\classes"
start "" /belownormal /wait /b "%JAVA%" -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -Dvlxwebview.host="%HOST%" -cp "%CP%" io.vlinx.webview.demo.ManualTestGuide %*
exit /b %ERRORLEVEL%
