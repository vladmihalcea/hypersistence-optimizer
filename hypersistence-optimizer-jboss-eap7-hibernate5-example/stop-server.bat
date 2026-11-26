@echo off
REM Stop the server started by start-server.bat. The Infinispan cluster keeps running: docker compose down stops it.

setlocal
if "%JBOSS_JAVA_HOME%" == "" set "JBOSS_JAVA_HOME=C:\Program Files\Eclipse Adoptium\jdk-8.0.482.8-hotspot"
if "%JBOSS_HOME%" == "" set "JBOSS_HOME=%~dp0server\wildfly-23.0.2.Final"
set "JAVA_HOME=%JBOSS_JAVA_HOME%"
set "NOPAUSE=true"

call "%JBOSS_HOME%\bin\jboss-cli.bat" --connect --command=:shutdown
