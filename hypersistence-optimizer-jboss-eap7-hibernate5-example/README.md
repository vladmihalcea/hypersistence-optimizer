# JBoss EAP 7.4 + Hibernate ORM 5.3 Runtime Monitor

Replicating prototype that runs on **JBoss EAP 7.4** (Java EE 8, Java 8) with the **Hibernate ORM 5.3** of its JPA
subsystem, the pairing EAP 7.4 ships with, and scans what Hibernate does at runtime:

- **when every Hibernate transaction starts and ends**, and which application method started it, for both
  resource-local (JDBC) and **JTA** transactions (EJB CMT, MDB deliveries, XA with JMS),
- **which SQL statements it generates**, all linked by the **`txId` MDC entry** (plus the database transaction id
  as `dbTxId`, and the command workflow as `workflowId`), with the **JDBC update count** of every DML statement,
- **which locks every statement acquires**, and **which sessions wait for the locks of the transaction**, with a
  lock report at the end of the transaction (PostgreSQL and Db2 for Linux, UNIX, and Windows),
- the **per-transaction Hibernate Statistics** (entities loaded, lazily fetched, inserted, updated, deleted,
  queries, flushes, connections, second-level cache hits, misses, and puts),
- the **content of the Hibernate Session** (persistence context) at the end of every transaction, including
  rolled back ones,
- **Dropwizard Metrics** reported the same way FlexyPool does it (`Slf4jReporter` + `JmxReporter`),
- the **Hypersistence Optimizer** mapping, configuration, and runtime findings, with the runtime ones (N+1 queries,
  pagination without ORDER BY, ...) linked to the transaction that caused them.

The forum application around it replicates a typical Java EE 8 setup: **EJBs**, **JPA entities** in two persistence
units deployed by the JBoss JPA subsystem, a **local-tx and an XA PostgreSQL DataSource**, **JMS** (a message-driven
bean), a **command framework** for batch-processing workflows whose steps run in shared, nested, or independent
transactions, and a **second-level cache** backed by an **Infinispan cluster** running in Docker.

Everything the monitor does is enabled through `persistence.xml` properties, so it can be dropped into an existing
application without changing its code. **Arquillian tests** deploy the packaged WAR to WildFly 23 (the JBoss EAP 7.4
base) on Java 8, or to a running JBoss EAP 7.4 server.

This module of the [Hypersistence Optimizer examples repository](../README.md) inherits the
`hypersistence-optimizer-public-parent` POM, so it uses the same Hypersistence Optimizer version as the other examples.

## JBoss EAP 7.4 and its Hibernate 5.3

The application uses Hibernate the way a Java EE 8 application on EAP 7.4 does: `META-INF/persistence.xml`,
`@PersistenceUnit` and `@PersistenceContext` injection, and the `org.hibernate` module of the server, so the WAR
bundles no Hibernate jar. Here's how the monitor and the rest of the setup fit into the JPA subsystem:

| Concern | Solution |
|---|---|
| The code runs on the Java 8 JVM of EAP 7.4 | The main code is compiled with `--release 8`. The tests use Java 17 (JUnit 6), and the managed server runs on `-Djboss.java.home` (Java 8). |
| The monitor plugs into a container-managed SessionFactory | Only Hibernate settings in `persistence.xml`: the custom `ConnectionProvider` decorates the DataSource instance the JPA subsystem passes to Hibernate, the custom transaction coordinator observes every Session, and the statistics factory attributes the events to the current transaction. |
| A resource-local and a JTA persistence unit | `forum-local` (`RESOURCE_LOCAL`, the `ForumDS` local-tx DataSource) for the Hibernate JDBC transactions of the `NOT_SUPPORTED` EJBs, and `forum-xa` (`JTA`, the `ForumXADS` XA DataSource) for the container transactions, which also enlist JMS. |
| JBoss closes a transaction-scoped EntityManager before Hibernate completes the transaction | The JBoss synchronization that closes the EntityManager runs before the Hibernate one, so the monitor records the outcome from the JTA status when the Session is closed, and still prints the persistence context. |
| Hibernate 5.3 has no `withOptions().readOnly(true)` | [`ResourceLocalTransactions`](webapp/src/main/java/com/vladmihalcea/jboss/hibernate/forum/persistence/ResourceLocalTransactions.java) opens a read-only Session with `FlushMode.MANUAL`, and calls `Connection.setReadOnly(true)` right after `begin()`. The JBoss pool restores the flag when it hands out the connection again. |
| The JPA subsystem replaces any second-level cache region factory with the embedded Infinispan of the server | `wildfly.jpa.regionfactory=false` keeps the application region factory, and `hibernate.cache.region_prefix=` (empty) keeps the shared `forum` region name. |
| EAP 7.4 ships no `hibernate-jcache` module | The WAR bundles `hibernate-jcache` 5.3.20 and the Infinispan 11 Hot Rod client (the Infinispan version of EAP 7.4), which uses the `org.wildfly.security.elytron` and `org.wildfly.common` modules of the server ([`jboss-deployment-structure.xml`](webapp/src/main/webapp/WEB-INF/jboss-deployment-structure.xml)). |
| EAP's SLF4J is 1.7.x (`org.slf4j` module, backed by the JBoss LogManager MDC) | The monitor compiles against `slf4j-api` 1.7.36 with `provided` scope, so `MDC.put("txId", ...)` writes into the JBoss LogManager MDC, and `%X{txId}` works in any JBoss pattern formatter. The SQL statements are logged once, by datasource-proxy, with their bind parameters, timing, and batch size, so Hibernate's `org.hibernate.SQL` logger stays off. |

## Verification status

- **Unit tests** (outside JBoss: the monitor tests on the local PostgreSQL `high_performance_java_persistence`
  database, the JTA tests on Narayana and HSQLDB, the webapp tests on HSQLDB): transaction start/end detection and
  origin, SQL linked by
  `txId`, MDC restored after commit, rollback, nested Sessions, and Sessions closed with an active transaction,
  persistence context dumps on commit and rollback, N+1 detection, the database transaction id, the update counts,
  the lock inspection with a blocked session (also on Db2 12.1, with `-Dmonitor.database=db2`), slow-transaction
  warnings, Dropwizard timers, histograms, gauges, and JMX MBeans, the Hypersistence Optimizer events, JTA
  transactions (Sessions joining, rolling back, rollback-only, and auto-closing with standalone Narayana and an XA
  HSQLDB DataSource), and the command workflows with resource-local transactions, bootstrapped from the real
  `persistence.xml`.
- **Arquillian tests** on WildFly 23.0.2 (`standalone-full.xml`, Java 8, Hibernate 5.3.20), with the local PostgreSQL and
  the two-node Infinispan cluster in Docker: the deployment, the CLI scripts, `forum.log` with the MDC pattern, both
  persistence units and DataSources, the EJBs, the JMS round trip through the message-driven bean, every workflow
  with both strategies, and the shared second-level cache.
- **Not yet run on JBoss EAP 7.4 itself**: WildFly 23.0.2 is the community base of EAP 7.4 (Hibernate 5.3.20,
  Infinispan 11, Narayana 5.10, Artemis 2.16, IronJacamar 1.4), so the tests are expected to pass with
  `-Djboss.home=C:\jboss-eap-7.4 -Dwildfly.unpack.skip=true`, but that has to be confirmed.

## Architecture

```
monitor/   hypersistence-optimizer-jboss-eap7-hibernate5-monitor.jar  -- the reusable Hibernate 5.3 monitor (Java 8)
webapp/    forum.war                                                  -- the JBoss EAP 7.4 forum application
docker/    Infinispan server configuration (docker-compose.yml starts PostgreSQL and the Infinispan cluster)
```

### The monitor

| Component | Hibernate hook | What it does |
|---|---|---|
| [`HibernateMonitor`](monitor/src/main/java/com/vladmihalcea/jboss/hibernate/monitor/HibernateMonitor.java) | `Service` registered by a `ServiceContributor` (Java `ServiceLoader`) | Owns the Dropwizard `MetricRegistry`, starts the reporters when the registry is built, and stops them when the `SessionFactory` is closed. |
| [`MonitoringConnectionProvider`](monitor/src/main/java/com/vladmihalcea/jboss/hibernate/monitor/connection/MonitoringConnectionProvider.java) | `hibernate.connection.provider_class` | Custom `ConnectionProvider`: takes the DataSource the JPA subsystem passes (or looks up a JNDI name) and decorates it with datasource-proxy, which logs every SQL statement with its bind parameters and JDBC update count, plus the JDBC `setAutoCommit`/`setReadOnly`/`commit`/`rollback` calls, and times the connection acquisition and lease. |
| [`LockMonitor`](monitor/src/main/java/com/vladmihalcea/jboss/hibernate/monitor/lock/LockMonitor.java) | datasource-proxy listener + `TransactionObserver.beforeCompletion` | With `hibernate.monitor.locks.inspect`, queries the lock tables on the connection of the transaction after every statement, and logs the locks the statement acquired, the sessions waiting for the locks of the transaction, and a lock report at the end of the transaction. See [Lock inspection](#lock-inspection). |
| [`MonitoringTransactionCoordinatorBuilder`](monitor/src/main/java/com/vladmihalcea/jboss/hibernate/monitor/transaction/MonitoringTransactionCoordinatorBuilder.java) | `hibernate.transaction.coordinator_class` | Builds the JDBC or the JTA transaction coordinator (`hibernate.monitor.transaction.coordinator`). Hibernate builds it in the Session constructor and passes the Session as an argument, so it attaches a `SessionMonitor` to every Session. |
| [`MonitoringJtaTransactionCoordinator`](monitor/src/main/java/com/vladmihalcea/jboss/hibernate/monitor/transaction/MonitoringJtaTransactionCoordinator.java) | `JtaTransactionCoordinatorImpl` subclass | Hibernate's JTA coordinator never calls `TransactionObserver.afterBegin`, since the transaction starts outside Hibernate, so this subclass detects when the Session joins a JTA transaction (`pulse()`, `explicitJoin()`). |
| [`SessionMonitor`](monitor/src/main/java/com/vladmihalcea/jboss/hibernate/monitor/transaction/SessionMonitor.java) | `TransactionObserver` + `BaseSessionEventListener` + `Synchronization` | Starts a `TransactionContext` (TSID `txId` + MDC) when the transaction begins or is joined (logging the JTA transaction id), prints the persistence context after the commit or rollback (but before Hibernate clears it), logs the transaction summary, and restores the MDC. Optionally resolves the database transaction id. |
| [`TransactionStatistics`](monitor/src/main/java/com/vladmihalcea/jboss/hibernate/monitor/statistics/TransactionStatistics.java) | `hibernate.stats.factory` | Extends `StatisticsImpl`, so the SessionFactory statistics are still collected, but also attributes every event, including the second-level cache hits, misses, and puts, to the current transaction. The SessionFactory statistics are exposed as Dropwizard gauges. |
| [`PersistenceContextPrinter`](monitor/src/main/java/com/vladmihalcea/jboss/hibernate/monitor/session/PersistenceContextPrinter.java) | `PersistenceContext` SPI | Renders the managed entities (status, lock mode, version, loaded state), uninitialized proxies, and collections, without initializing any lazy association. |
| [`metric`](monitor/src/main/java/com/vladmihalcea/jboss/hibernate/monitor/metric) package | n/a | Mirrors the FlexyPool metrics design: `Metrics`, `Timer`, `Histogram`, `MetricsFactory`, `DropwizardMetrics`, `ReservoirFactory`, `Slf4jMetricReporter`, and `JmxMetricReporter`. |
| [`TransactionEventHandler`](monitor/src/main/java/com/vladmihalcea/jboss/hibernate/monitor/optimizer/TransactionEventHandler.java) | Hypersistence Optimizer `EventHandler` | Decorates the Optimizer `LogEventHandler`: the runtime events triggered inside a transaction are added to its summary, the ones the Optimizer reports after the Session is closed (N+1 queries, redundant flushes, Session timeouts) are logged with the `txId` of that Session's last transaction, and all events are counted by priority as gauges. The Optimizer jar is an `optional` dependency of the monitor. |

With JTA, the order of the `afterCompletion` callbacks matters: the persistence context is printed by a
`Synchronization` Hibernate calls before it clears the persistence context, and, when JBoss closes the
transaction-scoped EntityManager first, from the Session close callback, using the JTA status of the transaction.

### The forum application

| Component | Kind | What it does |
|---|---|---|
| [`Post`, `PostComment`, `Tag`, `AuditLog`](webapp/src/main/java/com/vladmihalcea/jboss/hibernate/forum/domain) | JPA entities | `Post` has a workflow `status` and a `@Version`. The first three, and the `Post` collections, are cached in the `forum` second-level cache region. |
| [`persistence.xml`](webapp/src/main/resources/META-INF/persistence.xml) | JPA deployment descriptor | `forum-local` on the `ForumDS` local-tx DataSource with JDBC transactions, owning the schema (`create-drop`), and `forum-xa` on the `ForumXADS` XA DataSource with JTA transactions, both with the monitor settings. |
| [`PersistenceUnits`](webapp/src/main/java/com/vladmihalcea/jboss/hibernate/forum/persistence/PersistenceUnits.java) | `@Singleton @Startup` EJB | Gets both EntityManagerFactories (`@PersistenceUnit`), starts a Hypersistence Optimizer for each, and clears the Infinispan cache when the schema is recreated. |
| [`ForumService`](webapp/src/main/java/com/vladmihalcea/jboss/hibernate/forum/service/ForumService.java) | `@Stateless`, `NOT_SUPPORTED` | The transaction scenarios on `forum-local`: batched inserts, read-only transactions, dirty checking, N+1, rollback, slow transactions. |
| [`XaForumService`](webapp/src/main/java/com/vladmihalcea/jboss/hibernate/forum/service/XaForumService.java) | `@Stateless`, `REQUIRED` | The same entities through the `forum-xa` transaction-scoped EntityManager (`@PersistenceContext`), which joins the container-managed transaction. |
| [`WorkflowService`](webapp/src/main/java/com/vladmihalcea/jboss/hibernate/forum/service/WorkflowService.java) | `@Stateless`, `NOT_SUPPORTED` | Runs the command workflows with the `local` or the `jta` transaction strategy. |
| [`JmsReviewRequestPublisher`](webapp/src/main/java/com/vladmihalcea/jboss/hibernate/forum/jms/JmsReviewRequestPublisher.java) | `@Stateless`, `MANDATORY` | Sends the review request to `PostReviewQueue` through the `java:/JmsXA` pooled connection factory, so the message is sent only if the database transaction commits. The message carries the `postId`, `workflowId`, and producer `txId`. |
| [`PostReviewListener`](webapp/src/main/java/com/vladmihalcea/jboss/hibernate/forum/jms/PostReviewListener.java) | Message-driven bean | Reviews the post in the JTA transaction of the message delivery: restores the `workflowId` MDC, calls the external moderation service, sets the post status to `REVIEWED`, and writes an audit log entry naming the producer transaction. |
| [`HttpModerationService`](webapp/src/main/java/com/vladmihalcea/jboss/hibernate/forum/external/HttpModerationService.java) | External service client | Calls `ExternalModerationServlet` over HTTP (`HttpURLConnection`, 100 ms latency), which stands in for a third-party moderation API. |

### The command framework

The [`command`](webapp/src/main/java/com/vladmihalcea/jboss/hibernate/forum/command) package chains `Command` steps
into a `Workflow`. Every command declares the `TransactionDefinition` it needs (`REQUIRED`, `REQUIRES_NEW`, or
`NOT_SUPPORTED`, read-only or read-write), and receives the `CommandContext`, which carries the workflow id (also the
`workflowId` MDC entry), the attributes the steps pass to each other, the services, and the current Session:

```java
public class SavePostStep implements Command {

    @Override
    public TransactionDefinition transaction() {
        return TransactionDefinition.READ_WRITE;
    }

    @Override
    public void execute(CommandContext context) {
        Post post = context.require(WorkflowKeys.POST, Post.class);
        context.put(WorkflowKeys.POST, context.session().merge(post));
    }
}
```

A `TransactionStrategy` applies the definitions:

- `ResourceLocalTransactionStrategy` opens a Session and a Hibernate JDBC transaction on `forum-local`, and a
  read-only one through `ResourceLocalTransactions`, so PostgreSQL runs a read-only transaction.
- `JtaTransactionStrategy` delegates to the `JtaCommandExecutor` EJB, whose methods have the matching CMT attributes,
  and whose transaction-scoped `forum-xa` EntityManager gives the commands the Session of the current JTA transaction.
  A read-only JTA transaction is read-only at the Session level (`setDefaultReadOnly(true)`, `FlushMode.MANUAL`): the
  XA connection is enlisted by the container, so it isn't switched to a read-only database transaction.

`Commands.inTransaction(name, definition, commands...)` groups commands that share a transaction, and the returned
`WorkflowReport` lists every step with its transaction (`txId`, `jtaTxId`, `dbTxId`), so the tests can check where
each step ran. The [`workflow`](webapp/src/main/java/com/vladmihalcea/jboss/hibernate/forum/workflow) package defines:

| Workflow | Steps |
|---|---|
| `post-moderation` | `FetchPostStep` (read-only transaction) → `ModerateTitleStep` (external HTTP call, no transaction) → `SavePostStep` (read-write transaction) |
| `post-review` | `FetchPostStep` (read-only) → `RequestReviewStep` (read-write: status + JMS message, one XA transaction) → `AwaitReviewStep` (no transaction, polls until the MDB reviewed the post in its own transaction) → `PublishPostStep` (read-write) |
| `shared-transaction` | Three commands in one transaction and Session: the last one finds the entities the first ones persisted in the persistence context |
| `nested-transaction` | An outer transaction creates a tag, a nested `REQUIRES_NEW` transaction writes an audit log entry and commits, then the outer one fails and rolls back |
| `independent-transactions` | Three commands, each in its own transaction: the first two commit, the third one fails and rolls back alone |

### Infinispan second-level cache

[`docker-compose.yml`](docker-compose.yml) starts a two-node Infinispan 16.3 cluster (Hot Rod on `11222` and
`11322`), configured by [`infinispan-forum.xml`](docker/infinispan/infinispan-forum.xml) with a distributed `forum`
cache (`owners=2`, Java serialization encoding, 10-minute lifespan, no authentication). The application connects to
it with configuration only, no application code: Hibernate's standard JCache region factory and the Infinispan 11
remote JCache provider.

```xml
<property name="hibernate.cache.region.factory_class" value="jcache"/>
<property name="hibernate.javax.cache.provider" value="org.infinispan.jcache.remote.JCachingProvider"/>
<!-- or JBoss replaces the region factory with the embedded Infinispan of its own subsystem -->
<property name="wildfly.jpa.regionfactory" value="false"/>
<!-- or JBoss prefixes the region name with the persistence unit name -->
<property name="hibernate.cache.region_prefix" value=""/>
```

- The Hot Rod client reads [`hotrod-client.properties`](webapp/src/main/resources/hotrod-client.properties) from the
  classpath: the server list (`${forum.infinispan.servers:...}`, which the client resolves itself), the `BASIC` client
  intelligence, since the containers advertise their Docker network addresses, which the host can't reach, and the
  Java serialization marshaller with its class whitelist.
- Both persistence units share the `forum` region, so an entity cached by one is a cache hit for the other, and an
  update through one of them updates the entry the other reads.
- Since the cluster outlives the deployment, and `create-drop` restarts the identifier sequences, `PersistenceUnits`
  clears the cache when the schema is recreated, or the new rows would be served the entries of the dropped ones.
- The `forum.cache.enabled` and `forum.infinispan.servers` system properties (set by the CLI script from the
  `FORUM_CACHE_ENABLED` and `FORUM_INFINISPAN_SERVERS` environment variables) turn the cache off or point it to
  another cluster. JBoss resolves `${forum.cache.enabled:true}` in `persistence.xml`, since the CLI script enables
  the EE subsystem `spec-descriptor-property-replacement` attribute.

### Hypersistence Optimizer

[`PersistenceUnits`](webapp/src/main/java/com/vladmihalcea/jboss/hibernate/forum/persistence/PersistenceUnits.java)
starts the Optimizer (2.15.1, default `javax` jar) for each persistence unit when the application is deployed, and
closes it on undeploy:

```java
new HypersistenceOptimizer(
    new JpaConfig(entityManagerFactory)
        .setEventHandler(new TransactionEventHandler(monitor))
);
```

- The Optimizer decorates the SessionFactory the JPA subsystem builds (via its `SessionFactoryBuilderFactory`
  service), so its runtime checks cover the container-managed EntityManagers too, and the decoration coexists with
  the monitor hooks.
- The Optimizer logs on the `Hypersistence Optimizer` category, which the CLI script routes to `forum.log`.
- The deploy-time findings worth knowing for a replica of a customer setup:
  - `DataSourceConnectionProviderEvent` flags the custom `ConnectionProvider` itself, recommending the
    `DataSourceConnectionProvider` with chained DataSource proxies instead. The prototype keeps the custom provider
    on purpose, but it's the advice to give if the customer's provider only adds cross-cutting concerns.
  - `SkipAutoCommitCheckEvent` at deploy time, and `AutoCommittingConnectionEvent` at runtime: the JBoss pool hands
    out auto-commit connections, so Hibernate toggles auto-commit in every resource-local transaction.
  - `SchemaGenerationEvent` (`create-drop`) and `StatisticsGenerationEvent` are expected in this prototype.
- `GET /forum/api/optimizer` lists the events of both persistence units.

## Build and test

Requires Maven, Java 8 and Java 17 entries in `~/.m2/toolchains.xml` (the public parent compiles and tests with the
`jdk.version` toolchain, 17, while the main code targets `--release 8`), and, for the Arquillian tests, Docker and a
Java 8 JDK for the server. The monitor tests use the local PostgreSQL `high_performance_java_persistence` database
(`localhost:5432`, `postgres`/`admin`, the one the Hypersistence Optimizer test cases use), while the JTA tests (with a
standalone Narayana) and the webapp unit tests use HSQLDB in-memory databases, so none of them needs JBoss or Docker.
With `-Dmonitor.database=db2`, the monitor tests use the Db2 Community Edition of `docker-compose.yml` instead of
PostgreSQL (e.g., `mvn -pl monitor test -Dtest=LockMonitorTest -Dmonitor.database=db2`). Run the scripts from this
folder:

```bash
build.bat                 # mvn clean install: unit tests, forum.war, CLI scripts, PostgreSQL driver
test.bat                  # monitor tests only
test-arquillian.bat       # docker compose up + build + Arquillian tests against a managed WildFly 23.0.2 on Java 8
test-arquillian.bat ForumIT#testHypersistenceOptimizerReport   # a single Arquillian test (or class), no unit tests
test-arquillian.bat ForumIT#testHypersistenceOptimizerReport debug   # the same, the server waits for a debugger on 8787
start-server.bat          # WildFly 23.0.2 on Java 8 in a new window, forum.war deployed, debugger port 8787 (REST demo)
stop-server.bat           # stop it
```

From the repository root, the module is part of `test2.bat`. Since `-pl` selects projects rather than the modules of
an aggregator, list the submodules too:

```bash
mvn -pl hypersistence-optimizer-jboss-eap7-hibernate5-example,hypersistence-optimizer-jboss-eap7-hibernate5-example/monitor,hypersistence-optimizer-jboss-eap7-hibernate5-example/webapp clean install
```

### Docker services

```bash
docker compose up -d --wait               # the Infinispan cluster on 11222 and 11322
docker compose down -v                    # stop it and drop the data
docker compose --profile db2 up -d db2    # Db2 Community Edition on 50000 (APPDB, db2inst1/admin), for the monitor tests
```

The first start of the Db2 container creates the instance and the `APPDB` database, which takes a few minutes, until
`docker logs hypersistence-optimizer-jboss-db2` shows `Setup has completed`.

- The forum database runs on the local PostgreSQL server (`localhost:5432`, `postgres`/`admin`), whose
  `max_prepared_transactions` must be greater than `0`, since the XA DataSource needs it for the two-phase commit
  (`PREPARE TRANSACTION`). Create the database once with `psql -U postgres -c "create database forum"`. The
  `FORUM_DB_*` environment variables of the JBoss process point the DataSources to another server.
- The Infinispan REST API shows the cluster and the cache: `http://127.0.0.1:11222/rest/v2/container` and
  `http://127.0.0.1:11222/rest/v2/caches/forum?action=size`.

### Arquillian tests

The tests deploy the packaged `forum.war`, and check the HTTP responses, the database state through the REST
endpoints, the Infinispan REST API, and the `standalone/log/forum.log` lines of each request:

| Test | What it checks |
|---|---|
| [`ForumIT`](webapp/src/test/java/com/vladmihalcea/jboss/hibernate/forum/arquillian/ForumIT.java) | The JPA subsystem deploys both persistence units with Hibernate 5.3 and the cache, the datasource-proxy SQL (the only SQL log), the application log, and the Optimizer events carry the `txId` of their transaction, and the persistence context is printed at commit and rollback. |
| [`WorkflowIT`](webapp/src/test/java/com/vladmihalcea/jboss/hibernate/forum/arquillian/WorkflowIT.java) | Every workflow with the `local` and `jta` strategies: the transaction of each step, the read-only transaction, the external call without transaction, the rolled back and committed rows, and the JMS round trip, whose consumer log lines carry the producer's `workflowId` and `txId`. |
| [`SecondLevelCacheIT`](webapp/src/test/java/com/vladmihalcea/jboss/hibernate/forum/arquillian/SecondLevelCacheIT.java) | A cache miss and put, then a hit without SQL, a hit for the `forum-xa` unit in a JTA transaction, an update visible to both persistence units, and the entries on both Infinispan nodes. |

- [`ForumServerSetupTask`](webapp/src/test/java/com/vladmihalcea/jboss/hibernate/forum/arquillian/ForumServerSetupTask.java)
  configures the server by running the real `configure-forum.cli` and `remove-forum.cli` scripts with the server's
  `jboss-cli`, skipping only the `forum.war` deploy/undeploy, which Arquillian does itself. So the scripts are tested
  too, including a configure, remove, configure round trip.
- The tests run as a client (`testable = false`), so the WAR is deployed exactly as built.
- They are skipped unless one of these profiles is active:

| Profile | Server | Command |
|---|---|---|
| `arquillian-managed` | Unpacks WildFly 23.0.2 into `webapp/target`, or uses `-Djboss.home` with `-Dwildfly.unpack.skip=true`, and starts it with `standalone-full.xml` on `-Djboss.java.home` (Java 8) | `test-arquillian.bat` |
| `arquillian-remote` | A JBoss EAP 7.4 server that is already running with `standalone-full.xml` on `127.0.0.1:9990` | `mvn clean install -Parquillian-remote -Djboss.home=C:\jboss-eap-7.4` |

## Deploy to JBoss EAP 7.4

1. Start the Docker services: `docker compose up -d --wait`.
2. Start JBoss EAP 7.4 on Java 8 with the full profile, which includes JMS: `standalone.bat -c standalone-full.xml`.
3. Run `build.bat`, then `deploy.bat` with `JBOSS_HOME` set. It runs
   [`configure-forum.cli`](webapp/src/main/jboss/configure-forum.cli) from `webapp\target\jboss`, which:
   - deploys the PostgreSQL driver,
   - creates the `java:jboss/datasources/ForumDS` local-tx DataSource (`jta=false`) and the
     `java:jboss/datasources/ForumXADS` XA DataSource (`PGXADataSource`),
   - creates the `java:/jms/queue/PostReviewQueue` JMS queue,
   - defines the `forum.infinispan.servers` and `forum.cache.enabled` system properties, and enables the EE
     subsystem `spec-descriptor-property-replacement` attribute, so `persistence.xml` can use them,
   - adds a `forum.log` file handler whose pattern prints
     `[workflowId=%X{workflowId}] [txId=%X{txId}] [dbTxId=%X{dbTxId}]`,
   - deploys `forum.war`.

   The connection settings are server expressions with defaults matching `docker-compose.yml`, so they can be
   overridden with the `FORUM_DB_HOST`, `FORUM_DB_PORT`, `FORUM_DB_NAME`, `FORUM_DB_USER`, `FORUM_DB_PASSWORD`,
   `FORUM_INFINISPAN_SERVERS`, and `FORUM_CACHE_ENABLED` environment variables of the JBoss process. Use a dedicated
   database, since the schema is `create-drop`. [`remove-forum.cli`](webapp/src/main/jboss/remove-forum.cli) undoes
   all the changes.
4. Exercise the transaction scenarios and watch `standalone/log/forum.log`:

```bash
curl -X POST "http://localhost:8080/forum/api/posts?title=High-Performance+Java+Persistence&reviews=Excellent,Must+read&tags=java,hibernate"
curl "http://localhost:8080/forum/api/posts?max=5"                                # pagination without ORDER BY
curl "http://localhost:8080/forum/api/posts/1"                                   # read-only, FlushMode.MANUAL
curl "http://localhost:8080/forum/api/posts/1/title?unit=xa"                      # JTA, second-level cache hit
curl -X POST "http://localhost:8080/forum/api/posts/1/title?value=2nd+edition"    # dirty checking UPDATE
curl "http://localhost:8080/forum/api/comments"                                   # N+1 query issue (evict the cache first)
curl -X POST "http://localhost:8080/forum/api/cache/evict"                        # clear the second-level cache
curl -X POST "http://localhost:8080/forum/api/tags?name=java"                     # rolled back: duplicate tag
curl -X POST "http://localhost:8080/forum/api/slow?millis=1000"                   # exceeds the 500 ms threshold
curl "http://localhost:8080/forum/api/metrics"                                    # Dropwizard snapshot
curl "http://localhost:8080/forum/api/optimizer"                                  # Hypersistence Optimizer events

curl -X POST "http://localhost:8080/forum/workflows/post-moderation?postId=1&strategy=local"   # or strategy=jta
curl -X POST "http://localhost:8080/forum/workflows/post-review?postId=1"                      # JMS in the middle
curl -X POST "http://localhost:8080/forum/workflows/shared-transaction?prefix=a&strategy=jta"
curl -X POST "http://localhost:8080/forum/workflows/nested-transaction?prefix=b&strategy=local"
curl -X POST "http://localhost:8080/forum/workflows/independent-transactions?prefix=c&strategy=jta"
```

The workflow endpoints return the report, e.g.:

```
Workflow [post-moderation] 0SCMXK92MDX6S (jta) COMPLETED in 182 ms
  FetchPostStep [REQUIRED read-only] COMPLETED in 7 ms, txId=0SCMXK934DX71, jtaTxId=0:ffffac121001:-5e728613:6b0c822b:51
  ModerateTitleStep [NOT_SUPPORTED] COMPLETED in 135 ms, no transaction
  SavePostStep [REQUIRED read-write] COMPLETED in 39 ms, txId=0SCMXK9N0DX4V, jtaTxId=0:ffffac121001:-5e728613:6b0c822b:55
```

The report is captured when each command returns. With JTA, the container commits after that, so the flush, and
therefore the `dbTxId`, only show up in the transaction summary of `forum.log`, which also names the step that
started the transaction:

```
Transaction [0SCMXK934DX71] started by [com.vladmihalcea.jboss.hibernate.forum.workflow.FetchPostStep.execute(FetchPostStep.java:24) <- com.vladmihalcea.jboss.hibernate.forum.service.WorkflowService.moderatePost(WorkflowService.java:58)] in Session [758f7928-5bd5-4517-b831-45618408538d] with flushMode=AUTO within JTA transaction [0:ffffac121001:-5e728613:6b0c822b:51]
```

The metrics are also logged every minute by the `Slf4jReporter` and exposed as MBeans under the
`com.vladmihalcea.jboss.hibernate.monitor.metric.dropwizard.JmxMetricReporter.forum` and `...forum-xa` JMX domains.

## Sample output

The N+1 scenario, as logged by `HibernateMonitorTest` with Hibernate 5.3 (the repeated datasource-proxy
prefix and the SQL column aliases are shortened to `...`). Every line of the transaction carries the same `txId`, and
the summary reveals the 3 lazy fetches:

```
INFO  [txId=0SCMX85BSNC0X] [dbTxId=] SessionMonitor - Transaction [0SCMX85BSNC0X] started by [com.vladmihalcea.jboss.hibernate.monitor.AbstractMonitorTest.doInJPA(AbstractMonitorTest.java:103)] in Session [774b182d-78ae-4c97-943a-5dc1f0a04064] with flushMode=AUTO
DEBUG [txId=0SCMX85BSNC0X] [dbTxId=] SQL - ... Query:["select postcommen0_.id as id1_1_, ... from post_comment postcommen0_"], Params:[()]
DEBUG [txId=0SCMX85BSNC0X] [dbTxId=82] SessionMonitor - Transaction [0SCMX85BSNC0X] is running in database transaction [82]
DEBUG [txId=0SCMX85BSNC0X] [dbTxId=82] TransactionStatistics - Query [select pc from PostComment pc] returned 3 rows in 6 ms
DEBUG [txId=0SCMX85BSNC0X] [dbTxId=82] SQL - ... Query:["select post0_.id as id1_0_0_, ... from post post0_ where post0_.id=?"], Params:[(1)]
DEBUG [txId=0SCMX85BSNC0X] [dbTxId=82] TransactionStatistics - Entity [com.vladmihalcea.jboss.hibernate.monitor.domain.Post] was fetched lazily
DEBUG [txId=0SCMX85BSNC0X] [dbTxId=82] SQL - ... Query:["select post0_.id as id1_0_0_, ... from post post0_ where post0_.id=?"], Params:[(2)]
DEBUG [txId=0SCMX85BSNC0X] [dbTxId=82] TransactionStatistics - Entity [com.vladmihalcea.jboss.hibernate.monitor.domain.Post] was fetched lazily
DEBUG [txId=0SCMX85BSNC0X] [dbTxId=82] SQL - ... Query:["select post0_.id as id1_0_0_, ... from post post0_ where post0_.id=?"], Params:[(3)]
DEBUG [txId=0SCMX85BSNC0X] [dbTxId=82] TransactionStatistics - Entity [com.vladmihalcea.jboss.hibernate.monitor.domain.Post] was fetched lazily
DEBUG [txId=0SCMX85BSNC0X] [dbTxId=82] JdbcTransactionMethodListener - Connection [7] commit() took 0 ms
DEBUG [txId=0SCMX85BSNC0X] [dbTxId=82] JdbcTransactionMethodListener - Connection [7] setAutoCommit(true) took 0 ms
INFO  [txId=0SCMX85BSNC0X] [dbTxId=82] SessionMonitor - Transaction [0SCMX85BSNC0X] committed: Persistence context of Session [774b182d-78ae-4c97-943a-5dc1f0a04064] contains 6 entities and 3 collections
	PostComment#1 {status=MANAGED, lockMode=READ} loadedState=[post=Post#1, review=Review 1]
	...
	Post#1 {status=MANAGED, lockMode=READ, version=0} loadedState=[comments=<uninitialized>, title=Post 1, version=0]
	...
	Post.comments#1 {uninitialized}
	...
WARN  [txId=0SCMX85BSNC0X] [dbTxId=82] SessionMonitor - Transaction [0SCMX85BSNC0X] committed after 53 ms, exceeding the 50 ms threshold: sql=[statements=4, roundtrips=4, time=0 ms], entityQueries=1, entities=[loaded=6, fetched=3, inserted=0, updated=0, deleted=0], collections=[loaded=0, fetched=0, updated=0], flushes=[count=1, entities=6, time=0 ms], connections=1, persistenceContext=[entities=6, collections=3], dbTxId=82
```

## Configuration

Activate the monitor with these Hibernate settings in `persistence.xml` (see the forum
[`persistence.xml`](webapp/src/main/resources/META-INF/persistence.xml)):

```xml
<property name="hibernate.connection.provider_class"
          value="com.vladmihalcea.jboss.hibernate.monitor.connection.MonitoringConnectionProvider"/>
<property name="hibernate.transaction.coordinator_class"
          value="com.vladmihalcea.jboss.hibernate.monitor.transaction.MonitoringTransactionCoordinatorBuilder"/>
<property name="hibernate.generate_statistics" value="true"/>
<property name="hibernate.stats.factory"
          value="com.vladmihalcea.jboss.hibernate.monitor.statistics.TransactionStatisticsFactory"/>
```

For a JTA persistence unit, add:

```xml
<property name="hibernate.monitor.transaction.coordinator" value="jta"/>
```

The JPA subsystem passes the `jta-data-source` or `non-jta-data-source` to the `ConnectionProvider` and sets the
JBoss `JtaPlatform`. Outside a container, `hibernate.connection.datasource` can also be a JNDI name.

| Setting | Default | Description |
|---|---|---|
| `hibernate.monitor.unique_name` | `hibernate-monitor` | JMX domain suffix, like the FlexyPool unique name |
| `hibernate.monitor.metrics.factory` | `DropwizardMetrics.FACTORY` | `MetricsFactory` instance, class, or class name |
| `hibernate.monitor.metrics.log_reporter_millis` | 5 minutes | `Slf4jReporter` period, `0` disables it |
| `hibernate.monitor.metrics.jmx_enabled` | `true` | Expose the metrics as MBeans |
| `hibernate.monitor.transaction.coordinator` | `jdbc` | `jdbc` for resource-local transactions, `jta` to join the JTA transactions of the `JtaPlatform` |
| `hibernate.monitor.transaction.time_threshold_millis` | none | Longer transactions are logged with WARN |
| `hibernate.monitor.transaction.origin_frames` | `2` | Application stack frames logged as the transaction origin, e.g., `ForumService.findPost(...) <- ForumServlet.doGet(...)`. Hibernate, Optimizer, JDK, and JBoss (EJB interceptors, Undertow, Narayana, Artemis) frames are skipped |
| `hibernate.monitor.transaction.origin_excluded_packages` | none | Comma-separated class name prefixes of application infrastructure the origin skips as well. The forum excludes its command framework classes, so the origin shows the command, e.g., `FetchPostStep.execute(...) <- WorkflowService.moderatePost(...)` |
| `hibernate.monitor.connection.lease_time_threshold_millis` | none | Longer connection leases are logged with WARN |
| `hibernate.monitor.sql.log` | `true` | Log the SQL statements (DEBUG, `com.vladmihalcea.jboss.hibernate.monitor.SQL`), with the JDBC update count of the DML statements (`UpdateCount:1`, or `UpdateCount:[1, 1, 1]` for a batch) |
| `hibernate.monitor.persistence_context.log` | `true` | Log the persistence context at the end of every transaction |
| `hibernate.monitor.persistence_context.max_entries` | `100` | Maximum entities/collections printed per transaction |
| `hibernate.monitor.db_transaction_id.resolve` | `false` | Add the database transaction id to the `dbTxId` MDC entry. It costs one query after each statement until the database assigns the id (PostgreSQL, MySQL/MariaDB, Oracle, SQL Server, HSQLDB) |
| `hibernate.monitor.locks.inspect` | `false` | Inspect the locks of the transaction after every statement, and report the locks each statement acquired, the blocked sessions, and the locks held at the end of the transaction. It costs one roundtrip after each statement (PostgreSQL 9.6+, Db2 for Linux, UNIX, and Windows, Db2 for z/OS). See [Lock inspection](#lock-inspection) |
| `hibernate.monitor.locks.inspected_statements` | `all` | `all`, or `modifying`: only the statements that report an update count and the `SELECT ... FOR UPDATE` queries |
| `hibernate.monitor.locks.databases` | none | Db2 for z/OS only, and required there: the databases whose locks are inspected, e.g., `FORUMDB` or `FORUM*` (the `BLOCKING_THREADS` argument) |

## Lock inspection

With `hibernate.monitor.locks.inspect=true`, the monitor queries the lock tables of the database after every
successful statement of a transaction. It runs the queries on the connection of the transaction, so it sees the
transaction from the inside, and it never acquires a connection on its own. The queries bypass datasource-proxy, so
they're neither logged nor counted as application statements. The
[`LockMonitor`](monitor/src/main/java/com/vladmihalcea/jboss/hibernate/monitor/lock/LockMonitor.java) logger writes:

- `DEBUG`: the locks a statement acquired, which are the difference between the inspection after it and the previous
  one,
- `WARN`: every session that starts waiting for a lock of the transaction, once, when it's first seen,
- `INFO`, or `WARN` if the transaction blocked other sessions: the lock report at the end of the transaction, with the
  locks it held, and every session it blocked, with the longest wait time observed. The transaction summary adds
  `blockedSessions=N`.

Before a resource-local transaction commits, the monitor inspects the locks once more, since a session could have
started waiting after the last statement, e.g., while the application was calling a remote service. A JTA
transaction has released its connection after every statement (the JTA connection release mode), so its last
inspection is the one that follows its last statement, which is usually the flush at commit time.

Here's what `LockMonitorTest` logs on PostgreSQL when a transaction updates a `post` row, and another one tries to
update the same row before the first one commits:

```
DEBUG [txId=0SDV9HYRQ484N] SQL - Time:0, Success:True, UpdateCount:[1], Type:Prepared, Batch:True, ... Query:["update post set title=?, version=? where id=? and version=?"], Params:[(High-Performance Java Persistence, 2nd edition,1,1,0)]
DEBUG [txId=0SDV9HYRQ484N] LockMonitor - Statement [update post set title=?, version=? where id=? and version=?] acquired the locks [RowExclusiveLock on table post, ExclusiveLock on transaction 588537348]
WARN  [txId=0SDV9HYRQ484N] LockMonitor - Transaction [0SDV9HYRQ484N] blocks pid 55380 (application=PostgreSQL JDBC Driver, user=postgres) has been waiting for 40 ms for ShareLock on row post (0,1) of transaction 588537348: update post set title=$1 where id=$2
WARN  [txId=0SDV9HYRQ484N] LockMonitor - Transaction [0SDV9HYRQ484N] held the locks [AccessShareLock on table post, RowExclusiveLock on table post, ExclusiveLock on transaction 588537348] and blocked 1 session: [pid 55380 (application=PostgreSQL JDBC Driver, user=postgres) has been waiting for 46 ms for ShareLock on row post (0,1) of transaction 588537348: update post set title=$1 where id=$2]
INFO  [txId=0SDV9HYRQ484N] SessionMonitor - Transaction [0SDV9HYRQ484N] committed after 301 ms: sql=[statements=3, roundtrips=3, time=4 ms, updatedRows=1], ..., blockedSessions=1
```

And on Db2:

```
DEBUG [txId=0SDVA52R5643Y] LockMonitor - Statement [update post set title=?, version=? where id=? and version=?] acquired the locks [X on 1 row of DB2INST1.POST, IX on table DB2INST1.POST]
WARN  [txId=0SDVA52R5643Y] LockMonitor - Transaction [0SDVA52R5643Y] blocks application handle 978 (application=db2jcc_application, user=DB2INST1) has been waiting for 27 ms for X on row DB2INST1.POST, held in X: update post set title=? where id=?
WARN  [txId=0SDVA52R5643Y] LockMonitor - Transaction [0SDVA52R5643Y] held the locks [X on 1 row of DB2INST1.POST, IX on table DB2INST1.POST] and blocked 1 session: [application handle 978 (application=db2jcc_application, user=DB2INST1) has been waiting for 40 ms for X on row DB2INST1.POST, held in X: update post set title=? where id=?]
```

How each database is inspected:

| | PostgreSQL 9.6+ | Db2 for Linux, UNIX, and Windows |
|---|---|---|
| Held locks | `pg_locks` of `pg_backend_pid()`, without the virtual transaction id, index, sequence, and system catalog locks | `MON_GET_LOCKS` of `MON_GET_APPLICATION_HANDLE()`, without the package (`PLAN`) and variation locks, and without the `SYSIBM` catalog locks |
| Row locks | Not listed: PostgreSQL stores them in the rows, so the update count tells how many rows a statement locked, and a waiting session shows up as waiting for the transaction id, with the row (`ctid`) it wants | Counted per table and mode, e.g., `X on 3 rows of APP.POST` |
| Blocked sessions | The sessions whose `pg_blocking_pids` include the transaction, and the ones queued behind them (`behind pid ...`), with `pg_stat_activity` | `SYSIBMADM.MON_LOCKWAITS`, with the wait start time of `MON_GET_APPL_LOCKWAIT` |
| Wait time | `pg_locks.waitstart` (PostgreSQL 14+), or the start of the blocked statement | Milliseconds since the lock wait started |
| If an inspection fails | A failed statement aborts a PostgreSQL transaction, so the queries run in a savepoint, which is rolled back on failure | A failed statement doesn't abort a Db2 transaction, and the queries run with the `UR` isolation level, so they don't lock the catalog rows they read |

If an inspection fails, the monitor logs a `WARN` and stops inspecting the locks of that transaction, which goes on
unaffected. The inspection queries take some locks of their own, which last until the end of the transaction, but
they're left out of the report: `AccessShareLock` on `pg_locks`, `pg_class`, and `pg_stat_activity` on
PostgreSQL, and an `IS` lock on `SYSIBM.SYSTABLES` on Db2, which only an exclusive lock on these catalog tables would
conflict with.

With `hibernate.monitor.locks.inspected_statements=modifying`, only the statements that report an update count
(INSERT, UPDATE, DELETE) and the `SELECT ... FOR UPDATE` queries are followed by an inspection, which is what an
expensive inspection, like the Db2 for z/OS one, calls for.

### Db2 for z/OS (prototype, not verified on a z/OS server yet)

Db2 for z/OS keeps its locks in the IRLM, and has none of the `MON_GET_*` functions of Db2 for Linux, UNIX, and
Windows. What it offers:

| Need | Db2 for z/OS interface | Used by the monitor |
|---|---|---|
| Locks the transaction holds | The [`SYSIBMADM.BLOCKING_THREADS`](https://www.ibm.com/docs/en/SSEPEK_13.0.0/sqlref/src/tpc/db2z_bif_blockingthreads.html) table function (Db2 12 function level 100 with its APAR, Db2 13), which returns the locks and claims the threads hold on the given databases, including the row (`SUBTYPE` `18`, with the RID) and page (`00`) locks, with the LUWID, CORRID, CONNID, and user of the thread. It's the SQL form of the `-DISPLAY BLOCKERS` command, and it reports the authorization errors as rows of type `E` | Yes, `Db2zOSLockInspector` |
| Which thread is the transaction | The LUWID that Db2 derives from the DRDA correlation token of the connection (`DB2Connection.getDB2Correlator()`, e.g., `172.17.0.1.36726.261203135328` becomes `AC110001.OF76.261203135328`: IP address and port in hexadecimal, with a leading digit changed to a letter, 0 to G, 9 to P) | Yes, read by reflection through the pool wrapper, without a roundtrip |
| Sessions waiting for the locks | No SQL interface: the IFCID 150 lock records are read through the Instrumentation Facility Interface by the monitoring products (OMEGAMON, MainView, SYSVIEW). `-DISPLAY DATABASE ... LOCKS` shows the waiters of table space, table, and partition locks only | No |
| Who blocked whom, after the fact | The `DSNT376I` (timeout) and `DSNT375I` (deadlock) messages name the waiter and one holder, and their `THREAD-INFO` ends with the correlation token, `<ip.port.unique-id>` | The lock report logs the correlation token of the transaction, so these messages can be matched with its `txId` |

To enable it, list the databases of the application, since `BLOCKING_THREADS('*')` scans the whole IRLM:

```xml
<property name="hibernate.monitor.locks.inspect" value="true"/>
<property name="hibernate.monitor.locks.inspected_statements" value="modifying"/>
<property name="hibernate.monitor.locks.databases" value="FORUMDB"/>
```

Prerequisites, to check with the DBA:

- `BLOCKING_THREADS` is available (Db2 12 with the APAR that added it to function level 100, or Db2 13),
- the authorization ID of the application has `DISPLAYDB` (or `DISPLAY`, `DBMAINT`, `DBCTRL`, `DBADM`, `SYSOPR`,
  `SYSCTRL`, `SYSADM`) on the listed databases,
- APAR [PH25904](https://www.ibm.com/support/pages/apar/PH25904) (PTF UI71814) is applied, since, according to
  [this article](https://www.linkedin.com/pulse/db2-zos-long-running-transactions-revisited-thomas-baumann), cancelling
  a running `BLOCKING_THREADS` call without it can terminate the Db2 subsystem,
- the IRLM CPU cost of a `BLOCKING_THREADS` call on the application databases is acceptable at the rate of the
  modifying statements.

`Db2zOSLockProbeTest` checks all of the above against a Db2 for z/OS server, e.g., through an SSH tunnel, without
changing any data, and writes its findings to `monitor/target/db2zos-probe-<time>.txt`:

```bash
mvn -pl monitor test -Dtest=Db2zOSLockProbeTest -Ddb2zos.url=jdbc:db2://localhost:4460/LOCATION \
    -Ddb2zos.user=USER -Ddb2zos.password=PASSWORD -Ddb2zos.database=DBNAME -Ddb2zos.createTable=true \
    -Ddb2zos.commands=true
```

## Metrics

| Metric | Type | Description |
|---|---|---|
| `transactionMillis` | Timer | Hibernate transaction duration |
| `connectionAcquisitionMillis` | Timer | Time to get a connection from the JBoss pool |
| `connectionLeaseMillis` | Timer | How long Hibernate held each connection |
| `statementExecutionMillis` | Timer | JDBC statement (or batch) execution time |
| `queryExecutionMillis` | Timer | Entity query (JPQL/HQL, Criteria, native) execution time |
| `flushMillis` | Timer | Persistence context flush time |
| `concurrentConnectionsHistogram` | Histogram | Connections held concurrently |
| `concurrentTransactionsHistogram` | Histogram | Transactions running concurrently |
| `statementsPerTransactionHistogram` | Histogram | SQL statements per transaction |
| `managedEntitiesPerTransactionHistogram` | Histogram | Persistence context size at the end of the transaction |
| `hibernate.*` | Gauge | SessionFactory `Statistics` counters (`transactionCount`, `successfulTransactionCount`, `prepareStatementCount`, `entityLoadCount`, `entityFetchCount`, `secondLevelCacheHitCount`, `queryExecutionMaxTime`, ...) |
| `hypersistenceOptimizer.*` | Gauge | Hypersistence Optimizer events: `eventCount` and the count per priority (`BLOCKER`, `CRITICAL`, `MAJOR`, `MINOR`) |
