@echo off
REM Run the Hibernate monitor tests (the local PostgreSQL high_performance_java_persistence database, no JBoss or Docker).
REM Example: test.bat -Dtest=HibernateMonitorTest#testPersistenceContextIsPrintedAtCommit

pushd monitor
mvn test %*
popd
