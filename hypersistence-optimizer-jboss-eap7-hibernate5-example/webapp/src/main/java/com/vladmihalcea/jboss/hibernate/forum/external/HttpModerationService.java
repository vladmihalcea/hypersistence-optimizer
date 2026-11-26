package com.vladmihalcea.jboss.hibernate.forum.external;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * <code>HttpModerationService</code> calls the moderation service over HTTP, with the Java 8
 * {@link HttpURLConnection}. The service URL comes from the {@value #URL_PROPERTY} system property, and it defaults
 * to the simulated service of this application.
 *
 * @author Vlad Mihalcea
 */
public class HttpModerationService implements ModerationService {

    private static final Logger LOGGER = LoggerFactory.getLogger(HttpModerationService.class);

    public static final String URL_PROPERTY = "forum.moderation.url";

    public static final String DEFAULT_URL = "http://127.0.0.1:8080/forum/api/external/moderation";

    private static final int CONNECT_TIMEOUT_MILLIS = 5_000;

    private static final int READ_TIMEOUT_MILLIS = 10_000;

    private final String serviceUrl = System.getProperty(URL_PROPERTY, DEFAULT_URL);

    @Override
    public ModerationResult moderate(String text) {
        long startNanos = System.nanoTime();
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(serviceUrl + "?text=" + encode(text)).openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(CONNECT_TIMEOUT_MILLIS);
            connection.setReadTimeout(READ_TIMEOUT_MILLIS);
            int statusCode = connection.getResponseCode();
            if (statusCode != HttpURLConnection.HTTP_OK) {
                throw new IllegalStateException("The moderation service returned HTTP " + statusCode);
            }
            String moderated;
            try (InputStream body = connection.getInputStream()) {
                moderated = read(body).trim();
            }
            LOGGER.info(
                "The moderation service at [{}] answered in {} ms: [{}] -> [{}]",
                serviceUrl,
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos),
                text,
                moderated
            );
            return new ModerationResult(text, moderated);
        } catch (IOException e) {
            throw new IllegalStateException("The moderation service at [" + serviceUrl + "] could not be called", e);
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static String encode(String text) throws UnsupportedEncodingException {
        return URLEncoder.encode(text, StandardCharsets.UTF_8.name());
    }

    private static String read(InputStream inputStream) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[1024];
        int length;
        while ((length = inputStream.read(buffer)) != -1) {
            output.write(buffer, 0, length);
        }
        return new String(output.toByteArray(), StandardCharsets.UTF_8);
    }
}
