@echo off

set JAVA_HOME=%JAVA_HOME_17%
call mvn -pl hypersistence-optimizer-spring-boot3-example,hypersistence-optimizer-spring-boot-example,hypersistence-optimizer-spring-boot-jta-example,hypersistence-optimizer-glassfish-hibernate-example,hypersistence-optimizer-glassfish-hibernate4-example,hypersistence-optimizer-jboss-eap7-hibernate5-example,hypersistence-optimizer-jboss-eap7-hibernate5-example/monitor,hypersistence-optimizer-jboss-eap7-hibernate5-example/webapp clean install %* || exit /b

goto:eof