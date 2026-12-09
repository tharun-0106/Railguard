@echo off
rem Builds the experiments jar and runs one simulation, e.g.
rem   scripts\simulate.cmd --scenario scenarios\baseline.yaml --seed 1
setlocal
set "ROOT=%~dp0.."
call "%ROOT%\mvnw.cmd" -q -B -f "%ROOT%\pom.xml" -pl experiments -am package -DskipTests
if errorlevel 1 exit /b %errorlevel%
java -cp "%ROOT%\experiments\target\railguard-experiments.jar" io.railguard.experiments.SimulateMain %*
exit /b %errorlevel%
