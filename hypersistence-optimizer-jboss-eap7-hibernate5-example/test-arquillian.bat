@echo off
REM Run the Arquillian tests:
REM   1. start the two-node Infinispan cluster (11222, 11322) with docker-compose (the forum database runs on the
REM      local PostgreSQL, localhost:5432),
REM   2. build forum.war and unpack WildFly 23.0.2 (the JBoss EAP 7.4 base) into webapp\target,
REM   3. start it with standalone-full.xml (JMS) on Java 8, configure it with the project CLI scripts,
REM      deploy forum.war, and check the HTTP responses, the database state, and standalone\log\forum.log.
REM
REM   test-arquillian.bat                                                            all the Arquillian tests
REM   test-arquillian.bat ForumIT#testHypersistenceOptimizerReport                   a single test (or ForumIT)
REM   test-arquillian.bat ForumIT#testHypersistenceOptimizerReport debug             the same, with the server waiting
REM                                                                                  for a debugger on port 8787
REM   test-arquillian.bat -Djboss.home=C:\jboss-eap-7.4 -Dwildfly.unpack.skip=true   managed JBoss EAP 7.4
REM
REM With "debug", the managed server stops at startup until a debugger attaches to localhost:8787 (IDEA: Run > Edit
REM Configurations > Remote JVM Debug), so set the breakpoints in the application code first. To debug the test code
REM instead, add -Dmaven.failsafe.debug to the full-suite form: the test JVM then waits on port 5005.
REM
REM From PowerShell, quote the -D arguments ("-Djboss.home=..."), or PowerShell splits them at the first dot.
REM
REM To run the tests against a JBoss EAP 7.4 server that is already running with standalone-full.xml:
REM   mvn clean install -Parquillian-remote -Djboss.home=C:\jboss-eap-7.4

if "%JBOSS_JAVA_HOME%" == "" set "JBOSS_JAVA_HOME=C:\Program Files\Eclipse Adoptium\jdk-8.0.482.8-hotspot"

docker compose up -d --wait || exit /b 1

set "FIRST_ARG=%~1"
if not defined FIRST_ARG goto all
if "%FIRST_ARG:~0,1%" == "-" goto all

set "DEBUG_OPTIONS=-Djboss.debug.options=-Dforum.debug=false"
if /i "%~2" == "debug" (
    set "DEBUG_OPTIONS=-Djboss.debug.options=-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=8787"
    echo Once WildFly starts, it waits for a debugger on localhost:8787.
)

REM A single test class or method: only the webapp module is built, and the unit tests are skipped
mvn clean install -pl webapp -am -Parquillian-managed "-Djboss.java.home=%JBOSS_JAVA_HOME%" "-Dit.test=%FIRST_ARG%" -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false "%DEBUG_OPTIONS%"
exit /b %ERRORLEVEL%

:all
mvn clean install -Parquillian-managed "-Djboss.java.home=%JBOSS_JAVA_HOME%" %*
