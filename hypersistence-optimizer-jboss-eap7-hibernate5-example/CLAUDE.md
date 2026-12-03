# CLAUDE.md

Guidance for Claude Code (claude.ai/code) when working in this repository.

## Purpose

Replicating prototype for running the **Hibernate ORM 5.3** of the **JBoss EAP 7.4** JPA subsystem (Java EE 8,
Java 8) and scanning what Hibernate does: transaction boundaries (resource-local and JTA), SQL statements linked by
the `txId` MDC entry, per-transaction Hibernate Statistics, the persistence context content at transaction end, and
Dropwizard Metrics reported the FlexyPool way (Slf4j + JMX reporters). The forum webapp replicates a Java EE 8
customer setup: EJBs, JPA entities in two persistence units, local-tx + XA PostgreSQL DataSources, JMS (MDB), a
command/workflow framework, and an Infinispan second-level cache cluster. See `README.md` for how each piece is
wired into JBoss.

## Repository context

This folder is the `hypersistence-optimizer-jboss-eap7-hibernate5-example` module of the public Hypersistence
Optimizer examples repository (git, `core.autocrlf=true`). The history of the work is in `SESSION-SUMMARY.md`: the
module was first built on Hibernate 7.3 (bundled, Jakarta, Java 17) and then ported to the EAP 7.4 Hibernate 5.3 on
Java 8. Its root POM inherits `hypersistence-optimizer-public-parent` (`../pom.xml`), which matters in three ways:

- `hypersistence-optimizer.version` comes from the public parent (don't redefine it here). The module uses the
  default (javax) Optimizer jar, not the `jakarta` classifier.
- The parent adds the `maven-toolchains-plugin` (JDK from `~/.m2/toolchains.xml`, selected by `jdk.version=17`),
  `source/target 1.8` (replaced by our `release 8` / `testRelease 17`), filtered test resources (disabled in our root
  POM, or the `${jboss.home}` placeholders of `arquillian.xml` would be resolved at build time), and the plugin
  version properties `maven-compiler-plugin.version`/`maven-surefire-plugin.version`, which our root POM redefines
  (JUnit 6 needs surefire 3).
- The parent declares hsqldb, mysql-connector-java, postgresql, and datasource-proxy as **test** dependencies of
  every module. A direct test dependency beats a transitive compile one, so `webapp/pom.xml` declares
  datasource-proxy with `compile` scope, or it would be missing from the WAR. Check the WAR's `WEB-INF/lib` (25 jars)
  after changing dependencies.

The Java packages stay `com.vladmihalcea.jboss.hibernate.*`: the other modules use `io.hypersistence.optimizer.*`,
but the monitor skips `io.hypersistence.optimizer.` frames as Optimizer infrastructure when computing the transaction
origin, so application classes must not live there.

## Build & Test

Main code: Java 8 bytecode (`--release 8`). Tests: Java 17 (`testRelease 17`, JUnit 6), run on the Java 17
toolchain. The managed WildFly runs on `jboss.java.home`, which must be a Java 8 JDK
(`C:/Program Files/Eclipse Adoptium/jdk-8.0.482.8-hotspot`; `test-arquillian.bat` sets it). Local repository at
`d:/.m2/repository`. The monitor tests (`AbstractMonitorTest`: `HibernateMonitorTest`, `HypersistenceOptimizerTest`)
use the local PostgreSQL `high_performance_java_persistence` database (`localhost:5432`, `postgres`/`admin`,
`PostgreSQL95Dialect`, `create-drop`); `JtaMonitorTest` and the webapp unit tests use HSQLDB in-memory. None needs
JBoss or Docker. `-Dmonitor.database=db2` switches `AbstractMonitorTest` to Db2 (`AbstractMonitorTest.Database`:
`localhost:50000`, `APPDB`, `db2inst1`/`admin`, `DB297Dialect`), e.g. `-Dtest=LockMonitorTest -Dmonitor.database=db2`;
the `db2` service of `docker-compose.yml` (profile `db2`, so `docker compose up` doesn't start it) provides it, and
a local `ho-guide-db2` container with the same settings works too. On Db2, two `HibernateMonitorTest` tests fail by
design (no `dbTxId` query, JCC refuses `Connection.close()` with an open transaction, -4471).

Run the scripts from this module folder; from the repository root, `test2.bat` builds it with the other toolchain-17
modules (`-pl` lists the aggregator and its two submodules).

```bash
build.bat                 # mvn clean install -> webapp/target/forum.war + webapp/target/jboss/*.cli + postgresql.jar
test.bat                  # monitor tests only (forwards args, e.g. -Dtest=HibernateMonitorTest#testName)
test-arquillian.bat       # docker compose up --wait, then -Parquillian-managed: WildFly 23.0.2 (standalone-full.xml) on JDK 8
test-arquillian.bat ForumIT#testHypersistenceOptimizerReport   # one Arquillian test or class (webapp only, unit tests skipped)
test-arquillian.bat ForumIT#testHypersistenceOptimizerReport debug   # managed server suspends until a debugger attaches on 8787
start-server.bat          # long-running WildFly (unpacked into server/, gitignored), configure-forum.cli on the first run, redeploy after; debug port 8787
stop-server.bat           # :shutdown through jboss-cli
deploy.bat                # runs configure-forum.cli against a running EAP 7.4 started with standalone-full.xml (needs JBOSS_HOME)
docker compose up -d --wait   # Infinispan 16.3 on 11222/11322 (the forum database is on the local PostgreSQL 18, 5432)
```

Arquillian `*IT` tests (`ForumIT`, `WorkflowIT`, `SecondLevelCacheIT`) are compiled always but run only with
`-Parquillian-managed` or `-Parquillian-remote` (each profile adds exactly one container adapter; Arquillian fails
with two), and need the Docker services. Properties: `jboss.home`, `jboss.java.home` (Java 8), `wildfly.unpack.skip`,
`arquillian.launch` (selects the `arquillian.xml` qualifier). After changing `monitor`, install it (`mvn install`
from this folder) before running webapp tests alone. Run a single IT with `-Dit.test=SecondLevelCacheIT`. In Git
Bash, prefix `docker exec` commands that take container paths with `MSYS_NO_PATHCONV=1`.

## Architecture

- `monitor/` (jar, Java 8, Hibernate 5.3 `provided`) — `HibernateMonitor` is a Hibernate `Service` (registered via
  `ServiceContributor` in `META-INF/services`) owning the Dropwizard registry; components get it with
  `requireService(HibernateMonitor.class)`.
  - `connection/MonitoringConnectionProvider` — custom `ConnectionProvider` (the DataSource instance the JPA container
    passes in `hibernate.connection.datasource`, or a JNDI name) wrapped by datasource-proxy:
    `MonitoringQueryListener` (timing + per-tx counts), `JdbcTransactionMethodListener`
    (setAutoCommit/setReadOnly/commit/rollback), SQL log on `com.vladmihalcea.jboss.hibernate.monitor.SQL`.
  - `transaction/MonitoringTransactionCoordinatorBuilder` — builds the JDBC or JTA coordinator
    (`hibernate.monitor.transaction.coordinator=jdbc|jta`); Hibernate passes the Session as `Options` to
    `buildTransactionCoordinator`, so it attaches a `SessionMonitor` (TransactionObserver +
    `BaseSessionEventListener`) to every Session. The JTA coordinator never calls `afterBegin`, so
    `MonitoringJtaTransactionCoordinator` (subclass of `JtaTransactionCoordinatorImpl`, public 7-arg ctor with the
    user-transaction and thread-tracking flags from `SessionFactoryOptions`) reports the join from
    `pulse()`/`explicitJoin()`; the join can fire inside the `SessionImpl` constructor, so `SessionMonitor` must not
    assume a fully built Session (flush mode).
  - `TransactionContext` holds the TSID `txId`, MDC handling (nested-safe) and per-tx counters (SQL, entities,
    second-level cache, Optimizer events), bound to a ThreadLocal so the JDBC listener and Statistics can attribute
    events.
  - The persistence context is printed from a local `Synchronization.afterCompletion`, which runs after
    commit/rollback but before Hibernate clears the context. JBoss closes a transaction-scoped EntityManager from its
    own `afterCompletion`, which can run before Hibernate's: `SessionMonitor.end()` then records the outcome from the
    JTA status (COMMITTED/ROLLEDBACK) itself, and defers to the completion callbacks if the transaction is still in
    progress.
  - The monitor never acquires a JDBC connection on its own: the database transaction id is resolved only while the
    Session is physically connected (JTA releases the connection after every statement).
  - The SQL log line carries the JDBC update count (`MonitoringQueryLogEntryCreator`, `UpdateCount:1` or
    `UpdateCount:[1, 1]`), and the summary `updatedRows=N`. The SLF4J logging listener is built by hand (not
    `logQueryBySlf4j`) to set the entry creator, and added before `MonitoringQueryListener`, since datasource-proxy
    calls the listeners in order.
  - `lock/` (`hibernate.monitor.locks.inspect`, off by default, on in the forum units): `MonitoringQueryListener`
    passes `executionInfo.getStatement().getConnection()` (the original, unproxied Statement, so the inspection
    queries are neither logged nor counted) of every successful statement of a transaction owned by the same monitor
    to `LockMonitor`, which resolves a `LockInspector` from the first connection's metadata (`PostgreSQL` 9.6+,
    `DB2/...` = Db2 LUW; Db2 for z/OS reports `DB2` and is unsupported), diffs the held locks (`TransactionLocks`)
    to log what each statement acquired (DEBUG), logs new blocked sessions (WARN), and writes the lock report from
    `SessionMonitor.finish()`. `SessionMonitor.beforeCompletion` inspects once more only if the Session is
    physically connected (resource-local). `PostgreSQLLockInspector` sends `SAVEPOINT; SELECT
    pg_stat_clear_snapshot(); held locks; blocked sessions; RELEASE SAVEPOINT` in one `execute`, and rolls back to
    the savepoint on failure, since a failed query aborts a PostgreSQL transaction (`pg_stat_activity` is cached per
    transaction, hence the snapshot clear). `Db2LockInspector` uses `MON_GET_LOCKS` and `SYSIBMADM.MON_LOCKWAITS`
    `WITH UR`. When testing Db2 lock waits with the `db2` command line, use `+c`, or the CLP commits after every
    command. `locks.inspected_statements=modifying` limits the inspection to statements with an update count and
    `SELECT ... FOR UPDATE`/`KEEP UPDATE LOCKS` queries.
  - Db2 for z/OS (`Db2zOSLockInspector`, a prototype never run on z/OS; the client runs z/OS): detected by product
    name `DB2` + version `DSN...`, needs `hibernate.monitor.locks.databases` (never `*`, which scans the whole IRLM,
    and the list is validated because it's inlined into `SYSIBMADM.BLOCKING_THREADS('...')`). It filters the rows by
    the LUWID derived from the JCC correlation token (`Db2Correlator`: `getDB2Correlator()` by reflection through
    IronJacamar's `getUnderlyingConnection()` and the public `DB2Connection` interface; LUWID = hex IP.hex port.unique
    id, leading digit 0-9 → G-P). The unique id alone isn't unique: JCC derives it from the connect time (verified on
    LUW, where `getDB2Correlator()` equals `APPLICATION_ID()`). No waiters on z/OS (IFCID 150 is IFI-only), so the
    report carries the correlation token, which DSNT375I/DSNT376I print in THREAD-INFO. `Db2zOSLockProbeTest`
    (skipped without `-Ddb2zos.url`) verifies the assumptions through a tunnel and writes
    `target/db2zos-probe-*.txt`; it rolls back its updates and never prints other threads' rows.
  - `statistics/TransactionStatistics extends StatisticsImpl` (+ `TransactionStatisticsFactory`,
    `hibernate.stats.factory`).
  - `metric/` mirrors FlexyPool's `flexy-pool-core` metric API and `flexy-dropwizard-metrics` (plus `gauge`).
  - `optimizer/TransactionEventHandler` decorates the Hypersistence Optimizer `LogEventHandler` (optional
    dependency). Events inside a transaction go to its summary; events the Optimizer emits after its Session decorator
    is closed (N+1, redundant flush, timeout) are logged with the `txId` of the Session's last transaction, found
    through `TransactionContext.closedSession(monitor)`. The Optimizer logger is named `Hypersistence Optimizer`.
  - The transaction origin skips `org.hibernate.`, `io.hypersistence.optimizer.`, JDK, and JBoss frames (EJB
    `$$$view` proxies, `org.jboss.`, `org.wildfly.`, Undertow, Narayana, Artemis) plus
    `hibernate.monitor.transaction.origin_excluded_packages`, and is formatted by hand (no `StackWalker` on Java 8).
  - Tests: `HibernateMonitorTest`, `HypersistenceOptimizerTest`, `lock/LockMonitorTest` (local PostgreSQL or Db2,
    resource-local, `doInJPA` with the `EntityManager`, unwrapping the `Session` only for Hibernate-specific APIs;
    `LockMonitorTest` blocks a second transaction on a row lock, and waits for it on a connection of its own),
    `jta/JtaMonitorTest`
    (standalone Narayana 5.13 + `JBossStandAloneJtaPlatform` + HSQLDB `JDBCXADataSource` through
    `util/NarayanaTransactionalDataSource`).
- `webapp/` (war, finalName `forum`) — `META-INF/persistence.xml` defines `forum-local` (`RESOURCE_LOCAL`,
  `non-jta-data-source` ForumDS, JDBC coordinator, owns the `create-drop` schema) and `forum-xa` (`JTA`, ForumXADS),
  deployed by the JPA subsystem with the server Hibernate 5.3. `persistence/PersistenceUnits` (`@Singleton @Startup`,
  `@PersistenceUnit` EMFs) starts the Optimizer per unit (`JpaConfig`) and clears the Infinispan cache when the schema
  is recreated. `ResourceLocalTransactions` replaces the Hibernate 6+ `inTransaction`/`withOptions().readOnly()`:
  read-only = read-only Session + `FlushMode.MANUAL` + `Connection.setReadOnly(true)` after `begin()` (IronJacamar
  resets the flag when it reuses the connection; resetting it in `afterCompletion` would borrow a second connection,
  since Hibernate 5.3 releases it first).
  - Second-level cache, configuration only: `hibernate.cache.region.factory_class=jcache` (bundled hibernate-jcache
    5.3.20) and `hibernate.javax.cache.provider=org.infinispan.jcache.remote.JCachingProvider` (Infinispan 11.0.9),
    whose Hot Rod client reads `hotrod-client.properties` from the classpath (server list with a
    `${forum.infinispan.servers:...}` expression the client resolves, `BASIC` intelligence, Java serialization,
    `java_serial_whitelist`). Don't reintroduce a custom region factory or CacheManager holder. `persistence.xml` must set
    `wildfly.jpa.regionfactory=false`, or WildFly replaces any region factory with its embedded Infinispan one, and
    `hibernate.cache.region_prefix=""`, or JBoss prefixes the region with the unit name.
    `hibernate.cache.use_second_level_cache=${forum.cache.enabled:true}` is resolved by JBoss because the CLI script
    enables the EE subsystem `spec-descriptor-property-replacement`.
  - EJBs: `ForumService` (`NOT_SUPPORTED`, forum-local scenarios), `XaForumService` (`REQUIRED`,
    `@PersistenceContext(unitName = "forum-xa")`), `WorkflowService`, `JtaCommandExecutor` (CMT attributes per
    propagation, gets the Session from its transaction-scoped EntityManager), `JmsReviewRequestPublisher`
    (`MANDATORY`, `java:/JmsXA`), `PostReviewListener` MDB on `java:/jms/queue/PostReviewQueue`. EJB system exceptions
    arrive wrapped in `EJBException`, and commit-time flush failures of the JPA-bootstrapped SessionFactory in
    `javax.persistence.RollbackException`; `Responses.causedBy` walks the cause chain.
  - `command/` — `Command` + `TransactionDefinition` (REQUIRED/REQUIRES_NEW/NOT_SUPPORTED, read-only),
    `CommandContext` (workflowId MDC, attributes, services, current Session), `Commands.inTransaction` (shared tx),
    `ResourceLocalTransactionStrategy` / `JtaTransactionStrategy`, `WorkflowReport` with per-step txIds.
    `workflow/` defines post-moderation (RO → no tx + HTTP → RW), post-review (JMS in the middle, MDB in its own tx),
    shared, nested, and independent transaction workflows.
  - `WEB-INF/jboss-deployment-structure.xml` only adds the `org.wildfly.security.elytron` and `org.wildfly.common`
    modules, which the bundled Hot Rod client needs. CLI scripts live in `src/main/jboss`.
- webapp test `arquillian/` — client mode (`testable=false`, deploys `target/forum.war`): `ForumIT`, `WorkflowIT`,
  `SecondLevelCacheIT`, helpers `ForumClient`, `ReportLines`, `ServerLog` (reads `jboss.home/standalone/log` from a
  mark), `ForumServerSetupTask` (runs the real CLI scripts through `JBossCli`, minus the forum.war deploy/undeploy
  lines, as a configure → remove → configure round trip). Unit tests bootstrap the real `forum-local` unit with
  `Persistence.createEntityManagerFactory`, overriding the DataSource (HSQLDB), the dialect, and the cache.

## Conventions

- Main code must compile with `--release 8`: no records, text blocks, `var`, switch expressions, pattern matching,
  `List.of`/`Set.of`, `String.strip/isBlank/repeat`, `java.net.http`, or `StackWalker`. Tests may use Java 17.
- Hibernate 5.3 SPI differences already handled: `Configurable.configure(Map)` (raw), `SessionEventListener` has no
  default methods (extend `BaseSessionEventListener`), `getPersistenceContext()` (not `...Internal()`), no
  `getJpaEntityName()`, no `upsertEntity`/`queryCompiled` statistics, `StatisticsInitiator.STATS_BUILDER`.
- Compile against `slf4j-api` 1.7.x with `provided` scope (EAP's `org.slf4j` module); never bundle SLF4J, logback,
  Hibernate, jboss-logging, the javax.transaction API, wildfly-common, or Elytron in the WAR (`webapp/pom.xml` manages
  the transitive ones as `provided`). Java EE 8 APIs come from `javax:javaee-api` 8.0.1, `provided`.
- Monitor callbacks must never change the outcome of a transaction: catch and log `RuntimeException`s in Hibernate
  callbacks (a `Synchronization` failure becomes a `LocalSynchronizationException`, and a `TransactionObserver`
  failure in `beforeCompletion` marks the transaction for rollback). A monitor query on PostgreSQL must run in a
  savepoint, since any failed query aborts the transaction, and never after a failed statement.
- Never initialize proxies or lazy collections when printing the persistence context.
- `LogCapture` (test) snapshots the MDC on append, because logback copies the MDC lazily.
- Use a dedicated database: `hibernate.hbm2ddl.auto=create-drop`. The forum DataSources use the local PostgreSQL
  `forum` database (localhost:5432, `postgres`/`admin`), which needs `max_prepared_transactions > 0` for the XA
  DataSource (the local server has 10).
- Arquillian tests that read cached entities must not depend on rows created by other test classes: each deployment
  recreates the schema, and the identifiers restart.
