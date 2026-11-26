package com.vladmihalcea.jboss.hibernate.forum.arquillian;

import org.jboss.as.arquillian.container.ManagementClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * <code>JBossCli</code> runs the CLI scripts of the project ({@code webapp/target/jboss/*.cli}) with the
 * {@code jboss-cli} tool of the server under test, so the Arquillian tests also check the scripts users run.
 *
 * @author Vlad Mihalcea
 */
final class JBossCli {

    private static final Logger LOGGER = LoggerFactory.getLogger(JBossCli.class);

    /**
     * The folder where Maven copies the CLI scripts and the JDBC drivers they deploy.
     */
    static final Path SCRIPT_FOLDER = Path.of("target", "jboss").toAbsolutePath();

    private JBossCli() {
    }

    /**
     * Run a project CLI script against the server under test.
     *
     * @param managementClient the Arquillian management client, which provides the controller address
     * @param scriptName       the CLI script name (e.g., {@code configure-forum.cli})
     * @param lineFilter       the script lines to run (e.g., to skip the deployment Arquillian does itself)
     * @return the jboss-cli exit code
     */
    static int run(ManagementClient managementClient, String scriptName, Predicate<String> lineFilter)
        throws IOException, InterruptedException {
        List<String> lines = Files.readAllLines(SCRIPT_FOLDER.resolve(scriptName)).stream()
            .filter(line -> lineFilter.test(line.strip()))
            .collect(Collectors.toList());
        Path script = SCRIPT_FOLDER.resolve("arquillian-" + scriptName);
        Files.write(script, lines);

        Path jbossHome = Path.of(System.getProperty("jboss.home"));
        boolean windows = System.getProperty("os.name").toLowerCase().startsWith("windows");
        Path cli = jbossHome.resolve("bin").resolve(windows ? "jboss-cli.bat" : "jboss-cli.sh");
        String controller = managementClient.getMgmtProtocol() + "://"
                            + managementClient.getMgmtAddress() + ":"
                            + managementClient.getMgmtPort();

        List<String> command = new ArrayList<>();
        if (windows) {
            command.add("cmd");
            command.add("/c");
        }
        command.add(cli.toString());
        command.add("--connect");
        command.add("--controller=" + controller);
        command.add("--file=" + script.getFileName());

        // The scripts use relative paths (e.g., deploy hsqldb.jar), so jboss-cli runs from the script folder
        ProcessBuilder processBuilder = new ProcessBuilder(command)
            .directory(SCRIPT_FOLDER.toFile())
            .redirectErrorStream(true);
        processBuilder.environment().put("JBOSS_HOME", jbossHome.toString());
        processBuilder.environment().put("NOPAUSE", "true");
        String javaHome = System.getProperty("jboss.java.home");
        if (javaHome != null && !javaHome.isBlank()) {
            processBuilder.environment().put("JAVA_HOME", javaHome);
        }

        Process process = processBuilder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!process.waitFor(5, TimeUnit.MINUTES)) {
            process.destroyForcibly();
            throw new IllegalStateException("The [" + scriptName + "] script did not finish in 5 minutes:\n" + output);
        }
        int exitCode = process.exitValue();
        LOGGER.info("jboss-cli ran [{}] against [{}], exit code {}:\n{}", scriptName, controller, exitCode, output);
        return exitCode;
    }
}
