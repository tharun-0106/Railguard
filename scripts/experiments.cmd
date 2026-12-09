@echo off
rem Builds the experiments jar and runs it. Arguments are passed through, e.g.
rem   scripts\experiments.cmd --set holdout --policies all --seeds 50
setlocal
set "ROOT=%~dp0.."
call "%ROOT%\mvnw.cmd" -q -B -f "%ROOT%\pom.xml" -pl experiments -am package -DskipTests
if errorlevel 1 exit /b %errorlevel%
rem default --scenarios and --out paths are relative to the repository root
cd /d "%ROOT%"
java -jar "%ROOT%\experiments\target\railguard-experiments.jar" %*
exit /b %errorlevel%
