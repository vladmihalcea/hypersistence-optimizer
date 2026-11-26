@echo off
REM Build the monitor jar and the forum.war, run the unit tests (local PostgreSQL + HSQLDB), and copy the JBoss CLI scripts
REM and the JDBC drivers to webapp\target\jboss.

mvn clean install
goto:eof
