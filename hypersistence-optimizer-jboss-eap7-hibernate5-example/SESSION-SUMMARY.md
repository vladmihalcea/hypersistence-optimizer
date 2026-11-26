# Session summary: JBoss EAP 7.4 + Hibernate 5.3 + Hypersistence Optimizer example

Handoff notes from the Claude Code sessions that built this module. Start a new session in
`d:\Vlad\Work\GitHub\public-hypersistence-optimizer` and ask Claude Code to read
`@hypersistence-optimizer-jboss-eap7-hibernate5-example/SESSION-SUMMARY.md` (this file) and
`@hypersistence-optimizer-jboss-eap7-hibernate5-example/CLAUDE.md` before continuing. `README.md` in this folder is
the user-facing documentation; this file records how the module got here, the decisions behind it, and the traps that
cost time.

## Latest change: port to the EAP 7.4 Hibernate 5.3 (2026-11-29)

The user asked: "I wanted the stack to be JBoss 7.4 with Hibernate 5.3 as they were historically paired. Update the
module accordingly and the slides." Decisions the user made: use the **EAP JPA subsystem** (persistence.xml,
container-managed EntityManagerFactory/EntityManager, the server Hibernate 5.3.20), **Java 8** for the main code and
the server, and **keep the Docker Infinispan cluster** for the second-level cache.

- **Renamed** the module folder and artifactIds from `...-hibernate7-...` to `...-hibernate5-...`
  (`hypersistence-optimizer-jboss-eap7-hibernate5-{example,monitor,webapp}`); root `pom.xml`, `README.md`, and
  `test2.bat` follow. The `jta` module (javax→jakarta bridge) was **deleted**: Hibernate 5.3 is `javax`. Its Narayana
  tests moved to `monitor/.../jta/JtaMonitorTest` (now with Hibernate's `JBossStandAloneJtaPlatform`); the jakarta
  exception-translation test became a rollback-only test.
- **Build:** `jdk.version=17` (toolchain for javac and tests), `release 8` for main, `testRelease 17` for tests
  (JUnit 6). Hibernate 5.3.20 is `provided`; the Optimizer uses the default javax jar; Infinispan client 11.0.9
  (the EAP 7.4 version, last Java 8 Hot Rod client) talks to the Infinispan 16.3 servers fine.
- **Monitor port:** Java 8 syntax/APIs (no `StackWalker`, records, `List.of`, ...), raw `Map` in
  `Configurable.configure`, `BaseSessionEventListener`, `getPersistenceContext()`, 5.3 `JtaTransactionCoordinatorImpl`
  7-arg ctor (flags from `SessionFactoryOptions`), dialect classes `PostgreSQL81Dialect`/`Oracle8iDialect` and
  `txid_current_if_assigned()`, JPA entity name derived from the entity name.
- **Webapp port:** `META-INF/persistence.xml` (`forum-local` RESOURCE_LOCAL + `forum-xa` JTA) replaces the
  `.properties` bootstrap; `PersistenceUnits` uses `@PersistenceUnit` + `JpaConfig`; `XaForumService`,
  `PostReviewListener`, and `JtaCommandExecutor` use `@PersistenceContext(unitName = "forum-xa")`;
  `ResourceLocalTransactions` replaces `fromTransaction`/`inTransaction`/`withOptions().readOnly()`; text blocks,
  records, switch expressions, and `java.net.http` replaced (`HttpURLConnection`).
- **Traps found by the Arquillian runs (all fixed):**
  1. jboss-logging 3.3 from the provided Hibernate 5.3 broke the WildFly Arquillian client (`NoSuchMethodError
     Logger.getMessageLogger(Lookup, ...)`) → `webapp/pom.xml` manages jboss-logging 3.6.1 as `provided`.
  2. JBoss closes the transaction-scoped EntityManager from its own `afterCompletion` before Hibernate's, so the
     monitor logged "closed while transaction still active" and lost the JTA summaries → `SessionMonitor.end()` uses
     the JTA status (COMMITTED/ROLLEDBACK → record the outcome now; in progress → defer).
  3. Resetting `setReadOnly(false)` in a resource-local `afterCompletion` borrowed a second connection (Hibernate 5.3
     releases it first; the Optimizer reported `TransactionReconnectionEvent`) → removed; IronJacamar resets the flag
     when it reuses the connection (the WorkflowIT writes after read-only transactions confirm it).
  4. WildFly's `ServiceContributorImpl` replaces any region factory with `org.infinispan.hibernate.cache.v53.
     InfinispanRegionFactory` (embedded EAP Infinispan) → `wildfly.jpa.regionfactory=false` in `persistence.xml`
     (found by decompiling jipijapa-hibernate5-3). Also `hibernate.cache.region_prefix=` (empty).
  5. The container passes a `WildFlyDataSource` instance, not the JNDI name → the provider log names the monitor
     unique name instead.
  6. A JPA-bootstrapped SessionFactory wraps commit-time flush failures into `javax.persistence.RollbackException`
     → `Responses.causedBy` walks the cause chain (409 for duplicate tags).
  7. The Infinispan client's compile-scope jboss-logging, javax.transaction API, wildfly-common, and a mix of
     Elytron 1.12/2.6 jars ended up in the WAR (95 jars) → managed as `provided`, Elytron excluded, and
     `jboss-deployment-structure.xml` imports the `org.wildfly.security.elytron` and `org.wildfly.common` modules.
     The WAR now has 25 jars.
  8. `${forum.cache.enabled:true}` in `persistence.xml` needs the EE subsystem `spec-descriptor-property-replacement`
     (set by `configure-forum.cli`, reset by `remove-forum.cli`; no reload was needed on WildFly 23).
- **Simplified the second-level cache (2026-11-30):** the custom `SecondLevelCache` (programmatic Hot Rod client,
  reference-counted CacheManager) and `HotRodRegionFactory` were removed. `persistence.xml` now uses the standard
  `hibernate.cache.region.factory_class=jcache` and `hibernate.javax.cache.provider=
  org.infinispan.jcache.remote.JCachingProvider`, and the Hot Rod settings live in
  `webapp/src/main/resources/hotrod-client.properties` (the remote provider loads it from the classpath when no
  `hibernate.javax.cache.uri` is set; the client resolves the `${forum.infinispan.servers:...}` expression). Infinispan
  offers no Hot Rod region factory for Hibernate 5.3, and the EAP built-in one is embedded only, so JCache is the way
  to a remote cluster. The webapp suite (6 unit + 19 Arquillian) passed again after the change.
- **Local PostgreSQL (2026-12-01):** the forum now uses the local PostgreSQL 18 `forum` database (localhost:5432,
  `max_prepared_transactions=10`) instead of a Docker PostgreSQL on 5433: `docker-compose.yml` only runs Infinispan,
  and the CLI default port is 5432. The monitor tests use the local `high_performance_java_persistence` database.
- **Verified:** `mvn clean install -Parquillian-managed -Djboss.java.home=<JDK 8>` from this folder: 44 tests pass
  (monitor 19 incl. JTA 6, webapp unit 6, Arquillian 19) on WildFly 23.0.2, Java 8, Hibernate 5.3.20, PostgreSQL 17,
  Infinispan 16.3 cluster. The root `test2.bat` module list was not rerun after the port.
- **Git:** nothing of the port is committed (the Hibernate 7 version is `e2d428f`, unpushed). The slides live outside
  the repository, in `d:\Vlad\Work\GitHub\slides\JBoss-7-Hibernate-5` (the slides repository).

The sections below describe the original Hibernate 7.3 build. Where they mention the `jta` module, bundled
Hibernate/jboss-logging, Java 17, or the `.properties` bootstrap, the section above supersedes them.

## What the user asked for

The work was done in four requests, all completed:

1. "Create a replicating prototype that can scan when Hibernate transactions started, which SQL statements are
   generated linked by the TxID using MDC, using JBoss 7.4 and Hibernate 7.3 and custom ConnectionProvider and
   Hibernate Statistics and print the content of the Hibernate Session. Use Dropwizard Metrics in a similar way I'm
   doing for FlexyPool."
2. "Add support for Hypersistence Optimizer as well and Arquillian tests."
3. "Make sure that we have EJBs, JPA entities, both local and XA TX DS for PostgreSQL. Also add JMS and make sure tests
   cover all of them. Then create something like a Command abstraction with commands that can be chained for batch
   processing tasks [...]: commands that share the same TX, commands with nested TX, commands with different TXs. All
   of them should have a Context that we pass. [...] One step fetches an entity. The other calls an external service
   and changes it. The last one saves it. This example should use a read-only TX for step 1, no TX at step 2, a read
   write TX at the end. Another workflow involving JMS in the middle of the steps. And also let's add support for
   Infinispan as a cluster for 2nd level cache. Let's start Infinispan in Docker."
4. "Move this project as a dedicated module to d:\Vlad\Work\GitHub\public-hypersistence-optimizer and create an MD
   summary of this session [...]" (this file).

The project was first built as a standalone Maven project in `d:\Vlad\Work\GitHub\jboss-7-hibernate` (groupId
`com.vladmihalcea`, artifactIds `jboss-7-hibernate-*`), then moved here.

## Current state

- **Location:** `hypersistence-optimizer-jboss-eap7-hibernate7-example/` (aggregator POM) with the `monitor/` (jar),
  `jta/` (jar), and `webapp/` (war, `finalName` `forum`) submodules, plus `docker-compose.yml`, `docker/infinispan/`,
  the `*.bat` scripts, `README.md`, `CLAUDE.md`, and this file.
- **Maven coordinates:** groupId `io.hypersistence` (inherited), artifactIds
  `hypersistence-optimizer-jboss-eap7-hibernate7-{example,monitor,jta,webapp}`, version `1.0.0-SNAPSHOT`. Java
  packages are still `com.vladmihalcea.jboss.hibernate.*` on purpose (see the pitfalls below).
- **Repository wiring:** the root `pom.xml` lists the module after the GlassFish ones, `test2.bat` (the
  `JAVA_HOME_17` batch) builds the aggregator and its three submodules, and the root `README.md` describes the module.
- **Git:** the module, the root `pom.xml`, `README.md`, and `test2.bat` changes, and the Micronaut toolchain fix (see
  below) are committed on `master` as `e2d428f` ("Add a module to test Hypersistence Optimizer with JBoss 7").
- **Verified after the move:** `mvn -pl <aggregator>,<monitor>,<jta>,<webapp> clean install -Parquillian-managed
  -Djboss.java.home=<JDK 17>` from the repository root passes all 44 tests: monitor 13, JTA bridge 6, webapp unit 6,
  Arquillian 19 (`ForumIT` 8, `WorkflowIT` 9, `SecondLevelCacheIT` 2) on WildFly 23.0.2 with `standalone-full.xml`,
  PostgreSQL 17, and the two-node Infinispan cluster. The WAR has the same 90 `WEB-INF/lib` jars as before the move.
  Afterwards, every module of the root `test1.bat`, `test2.bat`, and `test3.bat` built with `BUILD SUCCESS` (Maven on
  JDK 25, `JAVA_HOME_17` for batches 2 and 3); `test2.bat` runs this module's unit tests only. The Arquillian suite was
  not repeated after the Micronaut fix, which doesn't touch this module.
- **Micronaut fix (same commit):** Maven runs on JDK 25, and the two Micronaut modules inherit `micronaut-parent`, not
  the public parent, so they had no toolchain; Micronaut Data 3.9's annotation processor fails on javac 25 (`Unable to
  implement Repository method: PostRepository.delete(Object entity)`). Both POMs now declare `maven-toolchains-plugin`
  1.1 selecting `${jdk.version}` (17). Every module must build on a newer JDK running Maven; modules that don't inherit
  the public parent need their own toolchain.
- **Not verified:** a real JBoss EAP 7.4 server. WildFly 23.0.2 is its community base (jboss-logging 3.4.1,
  Narayana 5.10.6, Artemis 2.16.0, IronJacamar 1.4.27); run the tests with
  `-Djboss.home=C:\jboss-eap-7.4 -Dwildfly.unpack.skip=true` (managed) or `-Parquillian-remote` to confirm.

## Environment

- Windows 11, Claude Code with both PowerShell and Git Bash. In Git Bash, `docker exec` commands with container paths
  need `MSYS_NO_PATHCONV=1`.
- Maven local repository `d:/.m2/repository` (configured in the Maven settings).
- `~/.m2/toolchains.xml` has JDK 8, 17, 21, 25, and 26. The public parent selects the toolchain from `jdk.version`
  (17 here). The managed WildFly runs on `-Djboss.java.home`, which defaults to the JDK running Maven, so pass
  `C:/Program Files/Eclipse Adoptium/jdk-17.0.18.8-hotspot` explicitly (`test-arquillian.bat` does, through
  `JBOSS_JAVA_HOME`).
- Docker (`docker compose up -d --wait` in this folder, project `hypersistence-optimizer-jboss`):
  PostgreSQL 17 on **5433** (`forum` database, `postgres`/`admin`, `max_prepared_transactions=50` for XA), Infinispan
  16.3.2 on **11222** and **11322** (`forum` distributed cache, owners=2, no authentication). Port 5432 belongs to a
  local PostgreSQL, and the repository root `docker-compose.yml` (MySQL 3306, PostgreSQL 16 on 5432) is unrelated.
  Another unrelated container (`riveran-docu-reap-postgres-1`, port 5438) may be running: leave it alone.
- The Arquillian managed run unpacks `wildfly-dist` 23.0.2.Final into `webapp/target` (about 340 MB).

## Commands

```bash
# from this folder
build.bat                       # mvn clean install (unit tests only)
test.bat                        # monitor tests only, forwards args (-Dtest=HibernateMonitorTest#name)
test-arquillian.bat             # docker compose up --wait + mvn clean install -Parquillian-managed on JDK 17
deploy.bat                      # configure-forum.cli against a running EAP 7.4 (standalone-full.xml, JBOSS_HOME)
docker compose up -d --wait     # PostgreSQL + Infinispan
docker compose down -v          # stop them and drop the data

# from the repository root
mvn -pl hypersistence-optimizer-jboss-eap7-hibernate7-example,hypersistence-optimizer-jboss-eap7-hibernate7-example/monitor,hypersistence-optimizer-jboss-eap7-hibernate7-example/jta,hypersistence-optimizer-jboss-eap7-hibernate7-example/webapp clean install
```

After changing `monitor` or `jta`, install them before running webapp tests alone (the webapp uses the monitor
test-jar). Logs to read after an Arquillian run: `webapp/target/wildfly-23.0.2.Final/standalone/log/forum.log`
(application, SQL, monitor, Optimizer; MDC pattern `[workflowId=] [txId=] [dbTxId=]`) and `server.log`, plus
`webapp/target/failsafe-reports/*.txt`.

## Architecture in one page

- **monitor** (reusable, enabled only through Hibernate settings):
  `HibernateMonitor` (Hibernate `Service` via `ServiceContributor`, owns the Dropwizard registry, Slf4j + JMX
  reporters like FlexyPool) · `MonitoringConnectionProvider` (custom `ConnectionProvider`, JNDI DataSource wrapped by
  datasource-proxy, SQL log + JDBC transaction method log) · `MonitoringTransactionCoordinatorBuilder` (JDBC or JTA
  coordinator, attaches a `SessionMonitor` to every Session) · `MonitoringJtaTransactionCoordinator` (detects JTA
  joins) · `SessionMonitor` (TSID `txId` MDC, origin, persistence context dump, summary, `dbTxId`) ·
  `TransactionContext` (per-transaction counters, ThreadLocal) · `TransactionStatistics extends StatisticsImpl`
  (per-transaction attribution, including second-level cache hits/misses/puts) · `PersistenceContextPrinter` ·
  `metric/` (FlexyPool metric API mirror) · `TransactionEventHandler` (Hypersistence Optimizer events linked to
  transactions).
- **jta**: `JavaxJtaPlatform` + `Jakarta*` adapters, so Hibernate 7 (`jakarta.transaction`) runs on the EAP 7.4
  `javax.transaction` TransactionManager, UserTransaction, and TransactionSynchronizationRegistry.
- **webapp**: entities `Post` (status, version), `PostComment`, `Tag`, `AuditLog`; `PersistenceUnits` (`@Singleton
  @Startup`) builds the `local` (ForumDS, JDBC transactions, owns the `create-drop` schema) and `xa` (ForumXADS, JTA)
  SessionFactories, each with its monitor and Optimizer, plus the Infinispan JCache manager; EJBs `ForumService`,
  `XaForumService`, `WorkflowService`, `JtaCommandExecutor`, `JmsReviewRequestPublisher`, MDB `PostReviewListener`;
  servlets `/forum/api/*`, `/forum/workflows/*`, and `/forum/api/external/moderation` (the fake external service).
- **command framework** (`webapp/.../command`): `Command`, `TransactionDefinition` (REQUIRED / REQUIRES_NEW /
  NOT_SUPPORTED, read-only), `CommandContext` (workflowId MDC, attributes, services, current Session),
  `Commands.inTransaction` (commands sharing one transaction), `ResourceLocalTransactionStrategy` and
  `JtaTransactionStrategy`, `WorkflowReport` (per-step `txId`/`jtaTxId`/`dbTxId`). Workflows: `post-moderation`
  (read-only → no transaction + HTTP → read-write), `post-review` (JMS in the middle, MDB in its own transaction,
  polling step without transaction), `shared-transaction`, `nested-transaction`, `independent-transactions`.
- **Arquillian** (`webapp/src/test/.../arquillian`): client mode (`testable = false`) deploying `target/forum.war`;
  `ForumServerSetupTask` runs the real `configure-forum.cli`/`remove-forum.cli` through `JBossCli` (minus the WAR
  deploy lines) as a configure → remove → configure round trip; `ServerLog` reads `forum.log` from a mark;
  `ForumClient`/`ReportLines` call the endpoints and parse the workflow reports.

## Decisions and pitfalls worth remembering

### JBoss EAP 7.4 vs. Hibernate 7.3

- EAP 7.4 is Java EE 8 (`javax.*`) and supports at most Java 17; Hibernate 7 is Jakarta and needs Java 17. Compile
  with `--release 17`.
- `jboss-deployment-structure.xml` excludes the `jpa` subsystem and the `javax.persistence.api`, `org.hibernate`, and
  `org.jboss.logging` modules, and adds `org.jboss.logmanager`. Hibernate 7 calls
  `Logger.getMessageLogger(MethodHandles.Lookup, ...)`, missing from EAP's jboss-logging 3.4, so the WAR bundles
  jboss-logging 3.6.1, which logs through the JBoss LogManager (so `org.hibernate.SQL` carries the MDC).
- SLF4J is `provided` (EAP's `org.slf4j` 1.7 module, backed by the JBoss LogManager MDC); never bundle SLF4J or
  logback in the WAR.
- Hibernate is bootstrapped natively from `forum-local.properties` / `forum-xa.properties` (no `persistence.xml`).
- The JBoss pool prefixes `StackTraceElement.toString()` with `deployment.forum.war//`, so the origin is formatted by
  hand.

### JTA

- Hibernate's JTA coordinator never calls `TransactionObserver.afterBegin`; `MonitoringJtaTransactionCoordinator`
  (subclass of `JtaTransactionCoordinatorImpl`, its public 6-arg constructor; the 4-arg one is package-private) detects
  the join in `pulse()`/`explicitJoin()`. The join can fire inside the `SessionImpl` constructor, so `SessionMonitor`
  must not assume a fully built Session (that's why the JTA start line doesn't show the flush mode).
- `delayedAfterCompletion` uses an `instanceof JtaTransactionCoordinatorImpl` check, so the coordinator is subclassed,
  not decorated.
- JTA `afterCompletion` order: local synchronizations (a rollback arrives as `STATUS_UNKNOWN`) → owner (auto-close of
  the Session → `SessionEventListener.end()`) → observers. The persistence context is printed from a local
  `Synchronization`, before the context is cleared.
- The monitor must **never acquire a JDBC connection** itself: JTA releases the connection after every statement, so
  the database transaction id is resolved after a statement or not at all. (A bug where `beforeCompletion` borrowed a
  connection after commit was found by the Optimizer's `TransactionReconnectionEvent` and fixed; a JTA test covers it.)
- A read-only JTA step is read-only at the Session level only (`setDefaultReadOnly`, `FlushMode.MANUAL`); the
  container enlists the XA connection, so PostgreSQL doesn't get a read-only transaction. The resource-local read-only
  step uses `withOptions().readOnly(true)`, which makes Hibernate 7 call `Connection.setReadOnly(true)`.
- EJB system exceptions arrive wrapped in `EJBException`; servlets and `JtaTransactionStrategy` unwrap them. WildFly
  logs `WFLYEJB0034` at ERROR for the deliberate `FailStep` failures (expected noise; annotating
  `WorkflowStepException` with `@ApplicationException(rollback = true)` would avoid it but changes semantics).
- The workflow report is captured when each command returns; with JTA, the flush happens at the container commit
  afterwards, so `dbTxId` appears only in the `forum.log` transaction summary.

### Hypersistence Optimizer (2.15.1, `jakarta` classifier)

- It detects Hibernate 7.3 through `org.hibernate.FindMultipleOption` and runs its 7.2 module; it decorates the
  SessionFactory through its `SessionFactoryBuilderFactory`, and coexists with the monitor hooks.
- Logger name: `Hypersistence Optimizer` (with a space), routed to `forum.log` by the CLI script.
- The event priority enum is `Event.Priority` (there is no `EventPriority`).
- Runtime events such as N+1 are emitted after `super.close()` of its Session decorator, so `TransactionEventHandler`
  finds the Session's last transaction through `TransactionContext.closedSession(monitor)`, a `WeakReference`
  ThreadLocal cleared when the next Session opens (no class loader leak on pooled JBoss threads, no stale MDC).
- `BidirectionalSynchronizationEvent` led to adding `Post.removeComment`; `DataSourceConnectionProviderEvent` flags the
  custom provider (kept on purpose); `SchemaGenerationEvent`/`StatisticsGenerationEvent` are expected.

### Infinispan second-level cache

- Hibernate JCache region factory + `infinispan-jcache-remote` 16.3.2 (Hot Rod), not the EAP Infinispan subsystem.
  One `forum` region for all entities and collections, shared by both SessionFactories.
- `BASIC` client intelligence (the containers advertise Docker-internal addresses), Java serialization marshaller with
  an allowlist, `application/x-java-serialized-object` encoding on the server cache.
- The cluster outlives deployments and `create-drop` restarts the identifiers, so `PersistenceUnits` clears the cache
  when the schema is recreated; otherwise new rows were served the old rows' cached state (this broke two ITs).
- The Hot Rod client needs wildfly-common 2.0.1 and Elytron 2.9.4; the test-scoped wildfly-arquillian stack would
  downgrade them in the WAR (nearest wins), so `webapp/pom.xml` pins them in `dependencyManagement`.
- Arquillian tests reading cached entities must not depend on rows created by other test classes.

### WildFly / Arquillian / CLI

- JMS needs `standalone-full.xml` (`arquillian.xml` `serverConfig`), and `java:/JmsXA` for the XA connection factory.
- `remove-forum.cli` removes the DataSources with `{allow-resource-service-restart=true}`, or they keep running until
  a reload and the driver undeploy is rolled back. Arquillian swallows teardown failures, hence the round trip in the
  setup task.
- Arquillian fails with two container adapters on the classpath; each profile adds exactly one.
- The first `remove-forum.cli` of each test class exits with code 1 (nothing to remove yet); that's expected.

### Living inside the public repository

- The root POM inherits `hypersistence-optimizer-public-parent`. `hypersistence-optimizer.version` comes from there.
  Overridden on purpose: `jdk.version=17` (toolchain), the plugin version properties (compiler 3.13.0, surefire and
  failsafe 3.5.5; JUnit 6 needs surefire 3), and `testResources` without filtering (the parent filters them, which
  would bake the `${jboss.home}` placeholders of `arquillian.xml` at build time). `release 17` wins over the parent's
  `source/target 1.8` (class files are major version 61).
- The parent adds hsqldb, mysql-connector-java, postgresql, and datasource-proxy as test dependencies everywhere. A
  direct test dependency beats the monitor's transitive compile one, so `webapp/pom.xml` declares datasource-proxy
  with `compile` scope. Compare `WEB-INF/lib` (90 jars) after dependency changes.
- Java packages stay `com.vladmihalcea.jboss.hibernate.*`: `SessionMonitor.isInfrastructure` skips
  `io.hypersistence.optimizer.` frames as Optimizer infrastructure when computing the transaction origin, so
  application code in that package (which the other modules use) would vanish from the origins.
- The repository uses `core.autocrlf=true`; files written on Windows are CRLF and are normalized on commit.
- `-pl <aggregator>` doesn't select its submodules (Maven 3), so `test2.bat` lists all four paths.

## Bugs found and fixed along the way (don't reintroduce)

- Transaction origin filtered out test classes → filter narrowed to the monitor's transaction package; later extended
  with JBoss frames (`$$$view`, `org.jboss.`, `org.wildfly.`, Undertow, Narayana, Artemis) and the
  `hibernate.monitor.transaction.origin_excluded_packages` setting (the forum excludes its command framework classes,
  so origins read `FetchPostStep.execute(...) <- WorkflowService.moderatePost(...)`).
- `connections=0` in JDBC transactions → count the connection at begin if already physically connected.
- NPE in the persistence context printer during a `Synchronization` turned into `LocalSynchronizationException` →
  null-safe code and catch `RuntimeException` in every Hibernate callback (the monitor must never change the outcome).
- `flushMode=null` at the JTA join → defensive `sessionMode()`.
- `LogCapture` snapshots the MDC on append because logback copies it lazily.
- Stale second-level cache across redeployments → cache cleared when the schema is recreated.
- Monitor borrowing a connection after commit → resolve `dbTxId` only while physically connected.

## Possible next steps

- Run the Arquillian suite on a real JBoss EAP 7.4 (Update 7+) on Java 17, managed or remote.
- Push `e2d428f` (public repository: the user decides when).
- Rerun `test-arquillian.bat` after any change to this module (memory-hungry: close other heavy processes first).
- Optionally add `JAVA_HOME=%JAVA_HOME_17%` to the root `test1.bat` for consistency. The old
  `d:\Vlad\Work\GitHub\jboss-7-hibernate` folder is superseded: its code by this module, and its `slides\` by
  `d:\Vlad\Work\GitHub\slides\JBoss-7-Hibernate-5`, where the client presentation now lives.
- Optionally make the JTA read-only workflow step also read-only at the database level, or document it as a limitation
  for the customer case (already noted in `README.md`).
- Optionally declare `WorkflowStepException` an application exception to silence the expected `WFLYEJB0034` errors.
- If IntelliJ is used, import the new module (the repository has an `.idea` folder).
