@echo off
rem Reproduces the live latency table in docs\RESULTS.md (and docs\results\live-loadtest.csv):
rem builds the service, starts Postgres with compose, then the Gatling simulation starts a fresh
rem service on its own "loadtest" schema, runs the rate ladder, stops the service and writes the table.
rem Ports: RAILGUARD_PORT (service, default 8080), RAILGUARD_DB_PORT (compose Postgres, default 5432).
rem Extra -D options pass through; quote those with commas, e.g.
rem   scripts\loadtest.cmd "-Dlevels=10,20,40" -DholdSeconds=30
setlocal
set "ROOT=%~dp0.."
call "%ROOT%\mvnw.cmd" -q -B -f "%ROOT%\pom.xml" -pl service,loadtest -am install -DskipTests
if errorlevel 1 exit /b %errorlevel%
docker compose -f "%ROOT%\docker-compose.yml" up -d --wait postgres
if errorlevel 1 exit /b %errorlevel%
call "%ROOT%\mvnw.cmd" -B -f "%ROOT%\pom.xml" -pl loadtest gatling:test -Dmanaged=true %*
exit /b %errorlevel%
