@echo off
REM Start WildFly 23.0.2 (the JBoss EAP 7.4 base) on Java 8 with the forum application, for the REST demo:
REM   1. start the two-node Infinispan cluster with docker-compose (the forum database runs on the local PostgreSQL),
REM   2. build forum.war, the CLI scripts, and the PostgreSQL driver into webapp\target,
REM   3. unpack WildFly 23.0.2 into the server folder on the first run (set JBOSS_HOME to use a JBoss EAP 7.4 instead),
REM   4. start it in a new window with standalone-full.xml (JMS), accepting a debugger on localhost:8787,
REM   5. configure it with configure-forum.cli on the first run, or redeploy forum.war on the next ones.
REM
REM Then call the REST endpoints (http://localhost:8080/forum/api/...), watch server\wildfly-23.0.2.Final\standalone\log\
REM forum.log, attach IDEA (Run > Edit Configurations > Remote JVM Debug, localhost:8787) to stop at breakpoints, and
REM run stop-server.bat when done.

setlocal
if "%JBOSS_JAVA_HOME%" == "" set "JBOSS_JAVA_HOME=C:\Program Files\Eclipse Adoptium\jdk-8.0.482.8-hotspot"
if "%JBOSS_HOME%" == "" set "JBOSS_HOME=%~dp0server\wildfly-23.0.2.Final"
set "JAVA_HOME=%JBOSS_JAVA_HOME%"
set "NOPAUSE=true"

pushd "%~dp0"

docker compose up -d --wait || goto failed

echo Building forum.war...
call mvn -q -pl webapp -am package -DskipTests || goto failed

if not exist "%JBOSS_HOME%\bin\standalone.bat" (
    echo Unpacking WildFly 23.0.2 into %~dp0server...
    call mvn -q -N dependency:unpack "-Dartifact=org.wildfly:wildfly-dist:23.0.2.Final:zip" "-DoutputDirectory=%~dp0server" || goto failed
)

call :running
if not errorlevel 1 (
    echo The server is already running.
) else (
    echo Starting %JBOSS_HOME% on Java 8, with a debugger port on 8787...
    start "WildFly 23.0.2 - forum" /D "%JBOSS_HOME%\bin" standalone.bat -c standalone-full.xml --debug 8787
    call :wait || goto failed
)

call "%JBOSS_HOME%\bin\jboss-cli.bat" --connect --command="/subsystem=datasources/data-source=ForumDS:read-resource" >nul 2>&1
if errorlevel 1 (
    echo Configuring the server with configure-forum.cli...
    pushd webapp\target\jboss
    call "%JBOSS_HOME%\bin\jboss-cli.bat" --connect --file=configure-forum.cli || (popd & goto failed)
    popd
) else (
    echo Redeploying forum.war...
    call "%JBOSS_HOME%\bin\jboss-cli.bat" --connect --command="deploy webapp\target\forum.war --force" || goto failed
)

echo.
echo The forum is running: curl http://localhost:8080/forum/api/optimizer
echo Application log: %JBOSS_HOME%\standalone\log\forum.log
popd
exit /b 0

:running
call "%JBOSS_HOME%\bin\jboss-cli.bat" --connect --command="read-attribute server-state" 2>nul | findstr /c:"running" >nul
exit /b %ERRORLEVEL%

:wait
for /l %%i in (1,1,90) do (
    call :running && exit /b 0
    REM ping as a 2-second sleep, since timeout fails when the output is redirected
    ping -n 3 127.0.0.1 >nul
)
echo The server did not start within 3 minutes.
exit /b 1

:failed
popd
exit /b 1
