@echo off
rem Builds the experiments jar and runs it. Arguments are passed through, e.g.
rem   scripts\experiments.cmd --set holdout --policies all --seeds 50
setlocal
set "ROOT=%~dp0.."
call "%ROOT%\mvnw.cmd" -q -B -f "%ROOT%\pom.xml" -pl experiments -am package -DskipTests
if errorlevel 1 exit /b %errorlevel%
java -jar "%ROOT%\experiments\target\railguard-experiments.jar" %*
exit /b %errorlevel%
