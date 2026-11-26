package com.vladmihalcea.jboss.hibernate.forum.arquillian;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <code>ForumClient</code> calls the forum endpoints of the deployed application.
 *
 * @author Vlad Mihalcea
 */
final class ForumClient {

    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .build();

    private final URI baseUri;

    ForumClient(URL forumUrl) {
        try {
            this.baseUri = forumUrl.toURI();
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException(e);
        }
    }

    record Response(int status, String body) {
    }

    Response get(String path) {
        return send(HttpRequest.newBuilder(baseUri.resolve(path)).GET().build());
    }

    Response post(String path) {
        return send(HttpRequest.newBuilder(baseUri.resolve(path)).POST(HttpRequest.BodyPublishers.noBody()).build());
    }

    Long createPost(String title, String review) {
        Response response = post("api/posts?title=" + encode(title) + "&reviews=" + encode(review));
        assertEquals(201, response.status(), response.body());
        Matcher matcher = Pattern.compile("Post \\[(\\d+)] created").matcher(response.body());
        assertTrue(matcher.find(), response.body());
        return Long.valueOf(matcher.group(1));
    }

    void evictSecondLevelCache() {
        assertEquals(200, post("api/cache/evict").status());
    }

    static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private Response send(HttpRequest request) {
        try {
            HttpResponse<String> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
            return new Response(response.statusCode(), response.body().strip());
        } catch (IOException e) {
            throw new IllegalStateException("The " + request.uri() + " request failed", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
