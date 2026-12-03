package com.vladmihalcea.jboss.hibernate.monitor.lock;

import ch.qos.logback.classic.spi.ILoggingEvent;
import com.vladmihalcea.jboss.hibernate.monitor.AbstractMonitorTest;
import com.vladmihalcea.jboss.hibernate.monitor.MonitorSettings;
import com.vladmihalcea.jboss.hibernate.monitor.domain.Post;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests {@code hibernate.monitor.locks.inspected_statements=modifying}, which skips the inspection after the queries
 * that don't lock rows on purpose.
 *
 * @author Vlad Mihalcea
 */
public class ModifyingStatementLockMonitorTest extends AbstractMonitorTest {

    @Override
    protected void additionalSettings(Map<String, Object> settings) {
        settings.put(MonitorSettings.LOCKS_INSPECT, true);
        settings.put(MonitorSettings.LOCKS_INSPECTED_STATEMENTS, "modifying");
    }

    @Test
    public void testOnlyModifyingStatementsAreInspected() {
        Long postId = doInJPA(entityManager -> {
            Post post = new Post().setTitle("High-Performance Java Persistence");
            entityManager.persist(post);
            return post.getId();
        });
        logs.clear();

        doInJPA(entityManager -> {
            entityManager.find(Post.class, postId).setTitle("High-Performance Java Persistence, 2nd edition");
        });

        List<String> acquiredLocks = logs.events(LockMonitor.class, "acquired the locks").stream()
            .map(ILoggingEvent::getFormattedMessage)
            .collect(Collectors.toList());
        assertEquals(1, acquiredLocks.size(), String.join("\n", acquiredLocks));
        assertTrue(acquiredLocks.get(0).startsWith("Statement [update post set title="), acquiredLocks.get(0));
        assertEquals(1, logs.events(LockMonitor.class, "held the locks").size());
    }
}
