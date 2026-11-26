package com.vladmihalcea.jboss.hibernate.forum.arquillian;

import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.arquillian.junit5.ArquillianExtension;
import org.jboss.arquillian.test.api.ArquillianResource;
import org.jboss.as.arquillian.api.ServerSetup;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.WebArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Deploys the packaged forum.war to JBoss (WildFly 23 / JBoss EAP 7.4), configured by the project CLI scripts, and
 * checks, through HTTP and the {@code standalone/log/forum.log} file, that:
 * <ul>
 *     <li>the JPA subsystem deploys both persistence units with the Hibernate ORM 5.3 of JBoss EAP 7.4,</li>
 *     <li>the SQL statements, logged once, by datasource-proxy, the application log, and the Hypersistence Optimizer
 *     events carry the {@code txId} MDC entry of the transaction that issued them,</li>
 *     <li>the persistence context is printed at commit and rollback.</li>
 * </ul>
 * The tests run as a client ({@code testable = false}), so no Arquillian protocol is packaged in the WAR and the
 * javax (EAP 7.4) vs. jakarta (Arquillian servlet protocol) split doesn't matter.
 *
 * @author Vlad Mihalcea
 */
@ExtendWith(ArquillianExtension.class)
@ServerSetup(ForumServerSetupTask.class)
public class ForumIT {

    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .build();

    @Deployment(testable = false)
    public static WebArchive forum() {
        return ShrinkWrap.createFromZipFile(WebArchive.class, Path.of("target", "forum.war").toFile());
    }

    @ArquillianResource
    private URL forumUrl;

    private final ServerLog forumLog = ServerLog.of("forum.log");

    @Test
    public void testHibernate53BootsInJBoss() {
        String log = forumLog.content();
        assertTrue(
            log.contains("JBoss deployed the [forum-local] and [forum-xa] persistence units with Hibernate ORM 5.3."),
            "The JPA subsystem did not deploy the persistence units with Hibernate 5.3"
        );
        assertTrue(log.contains("Hibernate monitor [forum] started"), "The local SessionFactory monitor did not start");
        assertTrue(log.contains("Hibernate monitor [forum-xa] started"), "The XA SessionFactory monitor did not start");
        // the JPA subsystem passes the ForumDS and ForumXADS DataSource instances to the custom ConnectionProvider
        assertTrue(
            log.contains("Hibernate monitor [forum] gets its JDBC Connections from the [org.jboss.as.connector.subsystems.datasources.WildFlyDataSource] DataSource"),
            "The custom ConnectionProvider did not get the local-tx DataSource"
        );
        assertTrue(
            log.contains("Hibernate monitor [forum-xa] gets its JDBC Connections from the [org.jboss.as.connector.subsystems.datasources.WildFlyDataSource] DataSource"),
            "The custom ConnectionProvider did not get the XA DataSource"
        );
        assertTrue(
            log.contains("The second-level cache region factories are [org.hibernate.cache.jcache.internal.JCacheRegionFactory]"),
            "The second-level cache is not connected to Infinispan"
        );
        // the Infinispan cluster outlives the deployment, so the entries of the dropped schema must be cleared
        assertTrue(
            log.contains("The database schema was recreated (create-drop), so the second-level cache was cleared"),
            "The second-level cache was not cleared after the schema was recreated"
        );
    }

    @Test
    public void testSqlStatementsAreLinkedToTheTransactionByTxId() {
        forumLog.mark();
        Response response = post("api/posts?title=High-Performance+Java+Persistence&reviews=Excellent,Must+read&tags=java,hibernate");
        assertEquals(201, response.status(), response.body());

        List<String> lines = forumLog.linesSinceMark();
        String txId = transactionId(lines, "ForumService.createPost");
        List<String> transactionLines = transactionLines(lines, txId);

        // datasource-proxy, decorating the JBoss DataSource in the custom ConnectionProvider
        assertLine(transactionLines, line -> line.contains("[SQL]") && line.contains("Name:forum") && line.contains("insert into post "));
        // only datasource-proxy logs the SQL statements, since org.hibernate.SQL would log them a second time
        assertTrue(
            transactionLines.stream().noneMatch(line -> line.contains("[SQL]") && !line.contains("Name:forum")),
            String.join("\n", transactionLines)
        );
        // the application log
        assertLine(transactionLines, line -> line.contains("[ForumService]") && line.contains("Creating post"));
        // the JDBC transaction boundary
        assertLine(transactionLines, line -> line.contains("[JdbcTransactionMethodListener]") && line.contains("commit()"));
        // the transaction summary, built from the Hibernate Statistics
        assertLine(transactionLines, line -> line.contains("committed after") && line.contains("inserted=5"));
    }

    @Test
    public void testReadOnlyTransactionPrintsThePersistenceContext() {
        Long postId = createPost("Read-only post", "Nice");
        forumLog.mark();
        Response response = get("api/posts/" + postId);
        assertEquals(200, response.status(), response.body());
        assertTrue(response.body().contains("title=Read-only post"), response.body());

        List<String> lines = forumLog.linesSinceMark();
        String txId = transactionId(lines, "ForumService.findPost");
        List<String> transactionLines = transactionLines(lines, txId);
        assertLine(transactionLines, line -> line.contains("started by") && line.contains("flushMode=MANUAL and readOnly=true"));
        assertLine(transactionLines, line -> line.contains("Persistence context of Session") && line.contains("(read-only by default)"));
        assertLine(lines, line -> line.contains("Post#" + postId + " {status=READ_ONLY"));
    }

    @Test
    public void testRollbackPrintsThePersistenceContext() {
        String tagName = "tag-" + System.nanoTime();
        assertEquals(201, post("api/tags?name=" + tagName).status());

        forumLog.mark();
        Response response = post("api/tags?name=" + tagName);
        assertEquals(409, response.status(), response.body());

        List<String> lines = forumLog.linesSinceMark();
        String txId = transactionId(lines, "ForumService.createTag");
        List<String> transactionLines = transactionLines(lines, txId);
        assertLine(transactionLines, line -> line.contains("rolled back: Persistence context of Session"));
        assertLine(transactionLines, line -> line.contains("rolled back after"));
        assertLine(lines, line -> line.contains("Tag#") && line.contains("name=" + tagName));
    }

    @Test
    public void testNPlusOneIsReportedByTheMonitorAndTheOptimizer() {
        for (int i = 1; i <= 3; i++) {
            createPost("N+1 post " + i, "Review " + i);
        }
        // otherwise, the lazy Post loads are second-level cache hits, not secondary queries
        assertEquals(200, post("api/cache/evict").status());
        forumLog.mark();
        assertEquals(200, get("api/comments").status());

        List<String> lines = forumLog.linesSinceMark();
        String txId = transactionId(lines, "ForumService.findAllCommentsWithPostTitle");
        List<String> transactionLines = transactionLines(lines, txId);
        assertLine(transactionLines, line -> line.contains("committed after")
                                             && line.matches(".*fetched=([3-9]|\\d{2,}).*")
                                             && line.contains("SecondaryQueryEntityFetchingEvent"));
        // reported by the Optimizer after the Session is closed, but still linked to the transaction
        assertLine(transactionLines, line -> line.contains("[Hypersistence Optimizer]") && line.contains("NPlusOneQueryEntityFetchingEvent"));
    }

    @Test
    public void testPaginationWithoutOrderByIsReportedByTheOptimizer() {
        createPost("Paginated post", "Review");
        forumLog.mark();
        assertEquals(200, get("api/posts?max=2").status());

        List<String> lines = forumLog.linesSinceMark();
        String txId = transactionId(lines, "ForumService.findPostTitles");
        List<String> transactionLines = transactionLines(lines, txId);
        assertLine(transactionLines, line -> line.contains("[Hypersistence Optimizer]") && line.contains("PaginationWithoutOrderByEvent"));
        assertLine(transactionLines, line -> line.contains("optimizerEvents=[PaginationWithoutOrderByEvent"));
    }

    @Test
    public void testHypersistenceOptimizerReport() {
        Response response = get("api/optimizer");
        assertEquals(200, response.status(), response.body());
        assertTrue(response.body().contains("SchemaGenerationEvent"), response.body());
        assertTrue(response.body().contains("StatisticsGenerationEvent"), response.body());
    }

    @Test
    public void testMetricsReport() {
        createPost("Metrics post", "Review");
        Response response = get("api/metrics");
        assertEquals(200, response.status(), response.body());
        assertTrue(response.body().contains("transactionMillis"), response.body());
        assertTrue(response.body().contains("hibernate.transactionCount"), response.body());
        assertTrue(response.body().contains("hypersistenceOptimizer.eventCount"), response.body());
    }

    private Long createPost(String title, String review) {
        Response response = post("api/posts?title=" + encode(title) + "&reviews=" + encode(review));
        assertEquals(201, response.status(), response.body());
        Matcher matcher = Pattern.compile("Post \\[(\\d+)] created").matcher(response.body());
        assertTrue(matcher.find(), response.body());
        return Long.valueOf(matcher.group(1));
    }

    /**
     * Find the id of the transaction started by the given application method.
     */
    private static String transactionId(List<String> lines, String originMethod) {
        Pattern pattern = Pattern.compile(
            "Transaction \\[(\\w+)] started by \\[[^\\]]*" + Pattern.quote(originMethod) + "\\("
        );
        for (String line : lines) {
            Matcher matcher = pattern.matcher(line);
            if (matcher.find()) {
                return matcher.group(1);
            }
        }
        return fail("No transaction started by " + originMethod + " in:\n" + String.join("\n", lines));
    }

    private static List<String> transactionLines(List<String> lines, String txId) {
        String mdc = "[txId=" + txId + "]";
        return lines.stream().filter(line -> line.contains(mdc)).collect(Collectors.toList());
    }

    private static void assertLine(List<String> lines, Predicate<String> predicate) {
        assertTrue(lines.stream().anyMatch(predicate), "No matching line in:\n" + String.join("\n", lines));
    }

    private Response get(String path) {
        return send(HttpRequest.newBuilder(uri(path)).GET().build());
    }

    private Response post(String path) {
        return send(HttpRequest.newBuilder(uri(path)).POST(HttpRequest.BodyPublishers.noBody()).build());
    }

    private Response send(HttpRequest request) {
        try {
            HttpResponse<String> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
            return new Response(response.statusCode(), response.body());
        } catch (IOException e) {
            throw new IllegalStateException("The " + request.uri() + " request failed", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private URI uri(String path) {
        try {
            return forumUrl.toURI().resolve(path);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private record Response(int status, String body) {
    }
}
