package com.vladmihalcea.jboss.hibernate.forum.arquillian;

import org.jboss.as.arquillian.api.ServerSetupTask;
import org.jboss.as.arquillian.container.ManagementClient;

/**
 * <code>ForumServerSetupTask</code> configures the server under test with the same CLI scripts users run
 * ({@code configure-forum.cli} and {@code remove-forum.cli}). Arquillian deploys and undeploys forum.war itself,
 * so the {@code deploy}/{@code undeploy} lines of the application are skipped.
 * <p>
 * Arquillian only logs the failures of {@link #tearDown}, so the setup runs a configure, remove, and configure round
 * trip: a broken {@code remove-forum.cli} script fails the setup, and, therefore, the tests.
 *
 * @author Vlad Mihalcea
 */
public class ForumServerSetupTask implements ServerSetupTask {

    public static final String CONFIGURE_SCRIPT = "configure-forum.cli";

    public static final String REMOVE_SCRIPT = "remove-forum.cli";

    @Override
    public void setup(ManagementClient managementClient, String containerId) throws Exception {
        // Best effort clean-up, in case a previous run was interrupted before its tear down
        remove(managementClient);

        configure(managementClient);
        requireSuccess(REMOVE_SCRIPT, remove(managementClient));
        configure(managementClient);
    }

    @Override
    public void tearDown(ManagementClient managementClient, String containerId) throws Exception {
        requireSuccess(REMOVE_SCRIPT, remove(managementClient));
    }

    private static void configure(ManagementClient managementClient) throws Exception {
        requireSuccess(
            CONFIGURE_SCRIPT,
            JBossCli.run(managementClient, CONFIGURE_SCRIPT, line -> !line.startsWith("deploy ../forum.war"))
        );
    }

    private static int remove(ManagementClient managementClient) throws Exception {
        return JBossCli.run(managementClient, REMOVE_SCRIPT, line -> !line.startsWith("undeploy forum.war"));
    }

    private static void requireSuccess(String scriptName, int exitCode) {
        if (exitCode != 0) {
            throw new IllegalStateException("The " + scriptName + " script failed with exit code " + exitCode);
        }
    }
}
