package com.vladmihalcea.jboss.hibernate.forum.web;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.ejb.EJBException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Request parsing and plain-text responses shared by the servlets.
 *
 * @author Vlad Mihalcea
 */
final class Responses {

    private static final Logger LOGGER = LoggerFactory.getLogger(Responses.class);

    private Responses() {
    }

    static String path(HttpServletRequest request) {
        String pathInfo = request.getPathInfo();
        return pathInfo == null ? "/" : pathInfo;
    }

    static String required(HttpServletRequest request, String name) {
        String value = request.getParameter(name);
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException("The [" + name + "] parameter is required");
        }
        return value;
    }

    static List<String> list(String value) {
        if (value == null || value.trim().isEmpty()) {
            return Collections.emptyList();
        }
        return Arrays.stream(value.split(","))
            .map(String::trim)
            .filter(element -> !element.isEmpty())
            .distinct()
            .collect(Collectors.toList());
    }

    /**
     * The container wraps the runtime exceptions of the EJBs into an {@link EJBException}.
     *
     * @param e the exception thrown by an EJB call
     * @return the application exception
     */
    static Throwable unwrap(Throwable e) {
        Throwable cause = e;
        while (cause instanceof EJBException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }

    /**
     * Check the whole cause chain, since a JPA-bootstrapped Hibernate wraps the commit-time flush failures into a
     * {@code javax.persistence.RollbackException}, and the EJB container wraps them into an {@code EJBException}.
     */
    static boolean causedBy(Throwable e, Class<? extends Throwable> type) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (type.isInstance(cause)) {
                return true;
            }
        }
        return false;
    }

    static void failure(HttpServletResponse response, RuntimeException e) throws IOException {
        Throwable cause = unwrap(e);
        if (cause instanceof IllegalArgumentException) {
            write(response, HttpServletResponse.SC_BAD_REQUEST, cause.getMessage());
            return;
        }
        LOGGER.error("Request failed", e);
        write(response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, cause.toString());
    }

    static void write(HttpServletResponse response, int status, String body) throws IOException {
        response.setStatus(status);
        response.setContentType("text/plain");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().println(body);
    }
}
