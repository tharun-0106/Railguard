@echo off
rem Model-checks the TLA+ spec with TLC.
rem   spec\run-tlc.cmd           both models
rem   spec\run-tlc.cmd main      Railguard.tla only, safety (Railguard.cfg) and liveness
rem                              (Railguard_liveness.cfg): TLC must find no error
rem   spec\run-tlc.cmd broken    Railguard_broken.tla only: TLC must report a double charge
rem Downloads the pinned tla2tools.jar into spec\lib on first use, verifies its SHA-256,
rem and writes TLC's output to spec\out\<config>.log. Exit code 0 only if every model
rem behaves as expected.
setlocal

set "TLC_VERSION=v1.7.4"
set "TLC_SHA256=936a262061c914694dfd669a543be24573c45d5aa0ff20a8b96b23d01e050e88"
set "TLC_URL=https://github.com/tlaplus/tlaplus/releases/download/%TLC_VERSION%/tla2tools.jar"
rem TLC's exit code when an invariant is violated
set "EXIT_SAFETY_VIOLATION=12"

set "SPEC=%~dp0"
set "SPEC=%SPEC:~0,-1%"
set "JAR=%SPEC%\lib\tla2tools.jar"
set "OUT=%SPEC%\out"
set "WHICH=%~1"
if "%WHICH%"=="" set "WHICH=all"
if not "%WHICH%"=="all" if not "%WHICH%"=="main" if not "%WHICH%"=="broken" (
  echo usage: %~nx0 [all^|main^|broken] 1>&2
  exit /b 2
)

if not exist "%SPEC%\lib" mkdir "%SPEC%\lib"
if not exist "%OUT%" mkdir "%OUT%"
if not exist "%JAR%" (
  echo Downloading tla2tools.jar %TLC_VERSION%
  curl.exe -fsSL -o "%JAR%.part" "%TLC_URL%"
  if errorlevel 1 exit /b 1
  move /y "%JAR%.part" "%JAR%" >nul
)
set "ACTUAL="
for /f "usebackq delims=" %%h in (`powershell -NoProfile -Command "(Get-FileHash -Algorithm SHA256 -LiteralPath '%JAR%').Hash.ToLower()"`) do set "ACTUAL=%%h"
if /i not "%ACTUAL%"=="%TLC_SHA256%" (
  echo tla2tools.jar SHA-256 mismatch: expected %TLC_SHA256%, got %ACTUAL%; deleted it 1>&2
  del /q "%JAR%"
  exit /b 1
)

set "FAILED=0"

if "%WHICH%"=="broken" goto broken
call :run_tlc Railguard Railguard auto
call :expect_pass Railguard "two intents satisfy every safety invariant"
call :run_tlc Railguard Railguard_liveness auto
call :expect_pass Railguard_liveness "one intent satisfies the safety invariants and EventuallyFinal"
if "%WHICH%"=="main" goto end

:broken
rem one worker: breadth-first, so the counterexample is a shortest one, the same every run
call :run_tlc Railguard_broken Railguard_broken 1
findstr /c:"Invariant NoDoubleCharge is violated" "%OUT%\Railguard_broken.log" >nul
if "%CODE%"=="%EXIT_SAFETY_VIOLATION%" if not errorlevel 1 (
  echo PASS: TLC rejects Railguard_broken.tla with a NoDoubleCharge counterexample
  goto end
)
echo FAIL: Railguard_broken.tla was not rejected with NoDoubleCharge ^(TLC exit %CODE%^), see %OUT%\Railguard_broken.log 1>&2
powershell -NoProfile -Command "Get-Content -Tail 40 -LiteralPath '%OUT%\Railguard_broken.log'" 1>&2
set "FAILED=1"

:end
exit /b %FAILED%

rem run_tlc <module> <name> <workers>: runs TLC on <module>.tla with <name>.cfg, writes out\<name>.log, sets CODE
:run_tlc
echo == TLC %TLC_VERSION%: %1.tla with %2.cfg
pushd "%SPEC%"
java -XX:+UseParallelGC -cp "%JAR%" tlc2.TLC -workers %3 -cleanup -metadir "%OUT%\states-%2" -config %2.cfg %1.tla > "%OUT%\%2.log" 2>&1
set "CODE=%errorlevel%"
popd
findstr /c:"states generated" /c:"depth of the complete state graph" /c:"Finished in" "%OUT%\%2.log"
exit /b 0

rem expect_pass <name> <what>: TLC must have exited 0 with no error
:expect_pass
findstr /c:"No error has been found" "%OUT%\%1.log" >nul
if "%CODE%"=="0" if not errorlevel 1 (
  echo PASS: %~2
  exit /b 0
)
echo FAIL: %1.cfg ^(TLC exit %CODE%^), see %OUT%\%1.log 1>&2
powershell -NoProfile -Command "Get-Content -Tail 40 -LiteralPath '%OUT%\%1.log'" 1>&2
set "FAILED=1"
exit /b 0
