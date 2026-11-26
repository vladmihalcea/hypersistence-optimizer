@echo off
REM Configure a running JBoss EAP 7.4 server and deploy forum.war (run build.bat first).
REM
REM The server must run the full profile, which includes JMS:  %JBOSS_HOME%\bin\standalone.bat -c standalone-full.xml
REM PostgreSQL and the Infinispan cluster must be running:       docker compose up -d --wait

if "%JBOSS_HOME%" == "" (
    echo Set JBOSS_HOME to the JBoss EAP 7.4 installation folder first.
    exit /b 1
)

pushd webapp\target\jboss
call "%JBOSS_HOME%\bin\jboss-cli.bat" --connect --file=configure-forum.cli
popd
