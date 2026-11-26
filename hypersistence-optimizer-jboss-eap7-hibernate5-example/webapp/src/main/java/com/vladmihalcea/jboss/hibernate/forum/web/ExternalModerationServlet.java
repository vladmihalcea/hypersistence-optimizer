package com.vladmihalcea.jboss.hibernate.forum.web;

import com.vladmihalcea.jboss.hibernate.forum.external.TitleModeration;

import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * <code>ExternalModerationServlet</code> simulates the remote moderation service, including its latency, so the
 * workflows make a real HTTP call while they hold no transaction.
 *
 * @author Vlad Mihalcea
 */
@WebServlet(urlPatterns = "/api/external/moderation")
public class ExternalModerationServlet extends HttpServlet {

    public static final long LATENCY_MILLIS = 100;

    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String text = request.getParameter("text");
        if (text == null || text.trim().isEmpty()) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, "The [text] parameter is required");
            return;
        }
        try {
            Thread.sleep(LATENCY_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        response.setContentType("text/plain");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().print(TitleModeration.moderate(text));
    }
}
