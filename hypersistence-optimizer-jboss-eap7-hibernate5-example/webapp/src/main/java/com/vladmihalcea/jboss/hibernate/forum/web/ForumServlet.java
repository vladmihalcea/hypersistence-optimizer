package com.vladmihalcea.jboss.hibernate.forum.web;

import com.codahale.metrics.ConsoleReporter;
import com.vladmihalcea.jboss.hibernate.forum.persistence.PersistenceUnits;
import com.vladmihalcea.jboss.hibernate.forum.service.ForumService;
import com.vladmihalcea.jboss.hibernate.forum.service.XaForumService;
import com.vladmihalcea.jboss.hibernate.monitor.HibernateMonitor;
import com.vladmihalcea.jboss.hibernate.monitor.metric.dropwizard.DropwizardMetrics;
import io.hypersistence.optimizer.HypersistenceOptimizer;
import io.hypersistence.optimizer.core.event.Event;
import org.hibernate.exception.ConstraintViolationException;

import javax.ejb.EJB;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static com.vladmihalcea.jboss.hibernate.forum.web.Responses.*;

/**
 * <code>ForumServlet</code> exposes the {@link ForumService} transaction scenarios as plain-text HTTP endpoints:
 * <pre>
 * POST /forum/api/posts?title=...&amp;reviews=a,b&amp;tags=x,y   create a post (batched INSERTs)
 * GET  /forum/api/posts?max=...                            pagination without ORDER BY (Optimizer runtime event)
 * GET  /forum/api/posts/{id}                               read-only transaction, two fetch queries
 * GET  /forum/api/posts/{id}/title?unit=local|xa           Session.find, served by the second-level cache
 * GET  /forum/api/posts/{id}/status                        the post workflow status
 * POST /forum/api/posts/{id}/title?value=...&amp;unit=local|xa UPDATE via dirty checking
 * GET  /forum/api/comments                                 N+1 query issue
 * POST /forum/api/tags?name=...                            rolled back if the tag exists already
 * GET  /forum/api/tags?prefix=...                          the tag names
 * GET  /forum/api/audit?workflowId=...                     the audit log messages of a workflow
 * POST /forum/api/slow?millis=...                          exceeds the transaction time threshold
 * POST /forum/api/cache/evict                              evict the second-level cache
 * GET  /forum/api/metrics                                  Dropwizard Metrics snapshot of both SessionFactories
 * GET  /forum/api/optimizer                                Hypersistence Optimizer events of both SessionFactories
 * </pre>
 *
 * @author Vlad Mihalcea
 */
@WebServlet(urlPatterns = "/api/*")
public class ForumServlet extends HttpServlet {

    @EJB
    private ForumService forumService;

    @EJB
    private XaForumService xaForumService;

    @EJB
    private PersistenceUnits persistenceUnits;

    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String path = path(request);
        try {
            if (path.equals("/comments")) {
                write(response, HttpServletResponse.SC_OK, String.join("\n", forumService.findAllCommentsWithPostTitle()));
            } else if (path.equals("/posts")) {
                String max = request.getParameter("max");
                List<String> titles = forumService.findPostTitles(max != null ? Integer.parseInt(max) : 10);
                write(response, HttpServletResponse.SC_OK, String.join("\n", titles));
            } else if (path.matches("/posts/\\d+")) {
                Long id = id(path);
                String post = forumService.findPost(id);
                writeOrNotFound(response, post, "Post [" + id + "] not found");
            } else if (path.matches("/posts/\\d+/title")) {
                Long id = id(path);
                String title = "xa".equalsIgnoreCase(request.getParameter("unit"))
                    ? xaForumService.findPostTitle(id)
                    : forumService.findPostTitle(id);
                writeOrNotFound(response, title, "Post [" + id + "] not found");
            } else if (path.matches("/posts/\\d+/status")) {
                Long id = id(path);
                Object status = forumService.findPostStatus(id);
                writeOrNotFound(response, status != null ? status.toString() : null, "Post [" + id + "] not found");
            } else if (path.equals("/tags")) {
                write(response, HttpServletResponse.SC_OK, String.join("\n", forumService.findTagNames(required(request, "prefix"))));
            } else if (path.equals("/audit")) {
                write(response, HttpServletResponse.SC_OK, String.join("\n", forumService.findAuditMessages(required(request, "workflowId"))));
            } else if (path.equals("/optimizer")) {
                write(response, HttpServletResponse.SC_OK, optimizerReport());
            } else if (path.equals("/metrics")) {
                write(response, HttpServletResponse.SC_OK, metricsReport());
            } else {
                notFound(response);
            }
        } catch (RuntimeException e) {
            failure(response, e);
        }
    }

    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String path = path(request);
        try {
            if (path.equals("/posts")) {
                Long id = forumService.createPost(
                    required(request, "title"),
                    list(request.getParameter("reviews")),
                    list(request.getParameter("tags"))
                );
                write(response, HttpServletResponse.SC_CREATED, "Post [" + id + "] created");
            } else if (path.matches("/posts/\\d+/title")) {
                Long id = id(path);
                String title = required(request, "value");
                if ("xa".equalsIgnoreCase(request.getParameter("unit"))) {
                    xaForumService.updatePostTitle(id, title);
                } else {
                    forumService.updatePostTitle(id, title);
                }
                write(response, HttpServletResponse.SC_OK, "Post [" + id + "] updated");
            } else if (path.equals("/tags")) {
                String name = required(request, "name");
                try {
                    Long id = forumService.createTag(name);
                    write(response, HttpServletResponse.SC_CREATED, "Tag [" + id + "] created");
                } catch (RuntimeException e) {
                    if (!causedBy(e, ConstraintViolationException.class)) {
                        throw e;
                    }
                    write(response, HttpServletResponse.SC_CONFLICT, "Tag [" + name + "] exists already, so the transaction was rolled back");
                }
            } else if (path.equals("/slow")) {
                String millis = request.getParameter("millis");
                long postCount = forumService.slowTransaction(millis != null ? Long.parseLong(millis) : 1000);
                write(response, HttpServletResponse.SC_OK, "The slow transaction counted " + postCount + " posts");
            } else if (path.equals("/cache/evict")) {
                forumService.evictSecondLevelCache();
                write(response, HttpServletResponse.SC_OK, "The second-level cache was evicted");
            } else {
                notFound(response);
            }
        } catch (RuntimeException e) {
            failure(response, e);
        }
    }

    private String optimizerReport() {
        return optimizerReport("forum", persistenceUnits.localOptimizer())
               + "\n" + optimizerReport("forum-xa", persistenceUnits.xaOptimizer());
    }

    private static String optimizerReport(String name, HypersistenceOptimizer hypersistenceOptimizer) {
        // the Optimizer event list is synchronized, so copying it takes a consistent snapshot
        List<Event> events = new ArrayList<>(hypersistenceOptimizer.getEvents());
        StringBuilder report = new StringBuilder()
            .append("Hypersistence Optimizer found ").append(events.size()).append(" issues in the [").append(name).append("] SessionFactory");
        for (Event event : events) {
            report.append("\n")
                .append(event.getPriority()).append(" - ")
                .append(event.getClass().getSimpleName()).append(" - ")
                .append(event.getDescription());
        }
        return report.toString();
    }

    private String metricsReport() {
        return metricsReport("forum", persistenceUnits.localMonitor())
               + "\n" + metricsReport("forum-xa", persistenceUnits.xaMonitor());
    }

    private static String metricsReport(String name, HibernateMonitor monitor) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ConsoleReporter reporter = ConsoleReporter
            .forRegistry(((DropwizardMetrics) monitor.getMetrics()).getMetricRegistry())
            .outputTo(newPrintStream(output))
            .convertDurationsTo(TimeUnit.MILLISECONDS)
            .convertRatesTo(TimeUnit.SECONDS)
            .build()) {
            reporter.report();
        }
        return "Metrics of the [" + name + "] SessionFactory\n" + new String(output.toByteArray(), StandardCharsets.UTF_8);
    }

    private static PrintStream newPrintStream(ByteArrayOutputStream output) {
        try {
            return new PrintStream(output, true, StandardCharsets.UTF_8.name());
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Long id(String path) {
        String[] segments = path.split("/");
        return Long.valueOf(segments[2]);
    }

    private static void writeOrNotFound(HttpServletResponse response, String body, String notFoundMessage) throws IOException {
        if (body != null) {
            write(response, HttpServletResponse.SC_OK, body);
        } else {
            write(response, HttpServletResponse.SC_NOT_FOUND, notFoundMessage);
        }
    }

    private static void notFound(HttpServletResponse response) throws IOException {
        write(response, HttpServletResponse.SC_NOT_FOUND, 
            "Unknown endpoint. Available endpoints:\n" +
            "POST /forum/api/posts?title=...&reviews=a,b&tags=x,y\n" +
            "GET  /forum/api/posts?max=...\n" +
            "GET  /forum/api/posts/{id}\n" +
            "GET  /forum/api/posts/{id}/title?unit=local|xa\n" +
            "GET  /forum/api/posts/{id}/status\n" +
            "POST /forum/api/posts/{id}/title?value=...&unit=local|xa\n" +
            "GET  /forum/api/comments\n" +
            "POST /forum/api/tags?name=...\n" +
            "GET  /forum/api/tags?prefix=...\n" +
            "GET  /forum/api/audit?workflowId=...\n" +
            "POST /forum/api/slow?millis=...\n" +
            "POST /forum/api/cache/evict\n" +
            "GET  /forum/api/metrics\n" +
            "GET  /forum/api/optimizer\n" +
            "POST /forum/workflows/{post-moderation|post-review|shared-transaction|nested-transaction|independent-transactions}\n"
        );
    }
}
