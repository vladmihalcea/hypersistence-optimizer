package com.vladmihalcea.jboss.hibernate.forum.web;

import com.vladmihalcea.jboss.hibernate.forum.command.WorkflowReport;
import com.vladmihalcea.jboss.hibernate.forum.service.WorkflowService;
import com.vladmihalcea.jboss.hibernate.forum.workflow.Workflows;

import javax.ejb.EJB;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;

import static com.vladmihalcea.jboss.hibernate.forum.web.Responses.*;

/**
 * <code>WorkflowServlet</code> runs the command workflows and returns their report, which lists every step with the
 * transaction it ran in. A failed workflow returns {@code 409 Conflict}, and the report shows which step failed.
 * <pre>
 * POST /forum/workflows/post-moderation?postId=...&amp;strategy=local|jta
 * POST /forum/workflows/post-review?postId=...                         (JTA: XA DataSource + JMS)
 * POST /forum/workflows/shared-transaction?prefix=...&amp;strategy=local|jta
 * POST /forum/workflows/nested-transaction?prefix=...&amp;strategy=local|jta
 * POST /forum/workflows/independent-transactions?prefix=...&amp;strategy=local|jta
 * </pre>
 *
 * @author Vlad Mihalcea
 */
@WebServlet(urlPatterns = "/workflows/*")
public class WorkflowServlet extends HttpServlet {

    @EJB
    private WorkflowService workflowService;

    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String workflow = path(request).substring(1);
        String strategy = request.getParameter("strategy") != null ? request.getParameter("strategy") : WorkflowService.LOCAL;
        try {
            WorkflowReport report;
            switch (workflow) {
                case Workflows.POST_MODERATION:
                    report = workflowService.moderatePost(postId(request), strategy);
                    break;
                case Workflows.POST_REVIEW:
                    report = workflowService.reviewPost(postId(request));
                    break;
                case Workflows.SHARED_TRANSACTION:
                    report = workflowService.sharedTransaction(required(request, "prefix"), strategy);
                    break;
                case Workflows.NESTED_TRANSACTION:
                    report = workflowService.nestedTransaction(required(request, "prefix"), strategy);
                    break;
                case Workflows.INDEPENDENT_TRANSACTIONS:
                    report = workflowService.independentTransactions(required(request, "prefix"), strategy);
                    break;
                default:
                    throw new IllegalArgumentException("Unknown workflow [" + workflow + "]");
            }
            write(response, report.succeeded() ? HttpServletResponse.SC_OK : HttpServletResponse.SC_CONFLICT, report.toString());
        } catch (RuntimeException e) {
            failure(response, e);
        }
    }

    private static Long postId(HttpServletRequest request) {
        return Long.valueOf(required(request, "postId"));
    }
}
