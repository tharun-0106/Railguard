@echo off
rem Builds the experiments jar and audits every scenario with a trivial router, e.g.
rem   scripts\audit.cmd --set all --seeds 3
setlocal
set "ROOT=%~dp0.."
call "%ROOT%\mvnw.cmd" -q -B -f "%ROOT%\pom.xml" -pl experiments -am package -DskipTests
if errorlevel 1 exit /b %errorlevel%
java -cp "%ROOT%\experiments\target\railguard-experiments.jar" io.railguard.experiments.AuditMain --dir "%ROOT%\scenarios" %*
exit /b %errorlevel%
