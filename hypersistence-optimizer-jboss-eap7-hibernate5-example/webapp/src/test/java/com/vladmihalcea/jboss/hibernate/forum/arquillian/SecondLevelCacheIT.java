package com.vladmihalcea.jboss.hibernate.forum.arquillian;

import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.arquillian.junit5.ArquillianExtension;
import org.jboss.arquillian.test.api.ArquillianResource;
import org.jboss.as.arquillian.api.ServerSetup;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.WebArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Checks the Hibernate second-level cache backed by the Infinispan cluster (docker-compose.yml): the entries loaded
 * by one SessionFactory are cache hits for the other one, an update made through one of them is visible to the other,
 * and both Infinispan nodes hold the cached entries.
 *
 * @author Vlad Mihalcea
 */
@ExtendWith(ArquillianExtension.class)
@ServerSetup(ForumServerSetupTask.class)
public class SecondLevelCacheIT {

    private static final List<String> INFINISPAN_NODES = List.of("http://127.0.0.1:11222", "http://127.0.0.1:11322");

    private static final HttpClient HTTP_CLIENT = HttpClient.newHttpClient();

    @Deployment(testable = false)
    public static WebArchive forum() {
        return ShrinkWrap.createFromZipFile(WebArchive.class, Path.of("target", "forum.war").toFile());
    }

    @ArquillianResource
    private URL forumUrl;

    private ForumClient client;

    private final ServerLog forumLog = ServerLog.of("forum.log");

    @BeforeEach
    public void init() {
        client = new ForumClient(forumUrl);
    }

    @Test
    public void testEntitiesAreCachedInTheInfinispanCluster() {
        Long postId = client.createPost("Second-level cache", "Fast");
        client.evictSecondLevelCache();

        // a cache miss: the post is loaded from PostgreSQL and stored in the Infinispan cluster
        forumLog.mark();
        assertEquals("Second-level cache", client.get("api/posts/" + postId + "/title").body());
        String summary = summary(forumLog.linesSinceMark(), "ForumService.findPostTitle");
        assertTrue(summary.contains("secondLevelCache=[hits=0, misses=1, puts=1]"), summary);

        // a cache hit: no SQL statement
        forumLog.mark();
        assertEquals("Second-level cache", client.get("api/posts/" + postId + "/title").body());
        summary = summary(forumLog.linesSinceMark(), "ForumService.findPostTitle");
        assertTrue(summary.contains("secondLevelCache=[hits=1, misses=0, puts=0]"), summary);
        assertTrue(summary.contains("sql=[statements=0"), summary);

        // a cache hit for the XA SessionFactory too, in a JTA transaction, since both share the Infinispan region
        forumLog.mark();
        assertEquals("Second-level cache", client.get("api/posts/" + postId + "/title?unit=xa").body());
        summary = summary(forumLog.linesSinceMark(), "XaForumService.findPostTitle");
        assertTrue(summary.contains("secondLevelCache=[hits=1, misses=0, puts=0]"), summary);
        assertTrue(summary.contains("jtaTxId=0:"), summary);

        // both nodes of the Infinispan cluster hold the entries (owners=2)
        for (String node : INFINISPAN_NODES) {
            assertTrue(Long.parseLong(infinispan(node, "/rest/v2/caches/forum?action=size")) > 0, node);
            assertTrue(infinispan(node, "/rest/v2/container").contains("\"cluster_size\":2"), node);
        }
    }

    @Test
    public void testUpdateThroughOneSessionFactoryIsVisibleToTheOther() {
        Long postId = client.createPost("Stale data", "Hmm");
        assertEquals("Stale data", client.get("api/posts/" + postId + "/title").body());
        assertEquals("Stale data", client.get("api/posts/" + postId + "/title?unit=xa").body());

        // the XA SessionFactory updates the post in a JTA transaction, which updates the shared cache entry
        assertEquals(200, client.post("api/posts/" + postId + "/title?unit=xa&value=Fresh+data").status());

        assertEquals("Fresh data", client.get("api/posts/" + postId + "/title").body());
        assertEquals("Fresh data", client.get("api/posts/" + postId + "/title?unit=xa").body());
    }

    /**
     * @return the summary line of the transaction started by the given application method
     */
    private static String summary(List<String> lines, String originMethod) {
        Pattern startPattern = Pattern.compile(
            "Transaction \\[(\\w+)] started by \\[[^\\]]*" + Pattern.quote(originMethod) + "\\("
        );
        for (String line : lines) {
            Matcher matcher = startPattern.matcher(line);
            if (matcher.find()) {
                String summaryPrefix = "Transaction [" + matcher.group(1) + "] committed after";
                return lines.stream()
                    .filter(candidate -> candidate.contains(summaryPrefix))
                    .findFirst()
                    .orElseGet(() -> fail("No summary for transaction " + matcher.group(1)));
            }
        }
        return fail("No transaction started by " + originMethod + " in:\n" + lines.stream().collect(Collectors.joining("\n")));
    }

    private static String infinispan(String node, String path) {
        try {
            HttpResponse<String> response = HTTP_CLIENT.send(
                HttpRequest.newBuilder(URI.create(node + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, response.statusCode(), node + path);
            return response.body().strip();
        } catch (IOException e) {
            throw new IllegalStateException("The Infinispan node " + node + " is not reachable", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
