package com.vladmihalcea.jboss.hibernate.monitor.lock;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the parts of the Db2 for z/OS lock inspection that don't need a Db2 for z/OS server: the
 * {@code BLOCKING_THREADS} codes, the database filter, the server detection, and the correlation token lookup.
 *
 * @author Vlad Mihalcea
 */
public class Db2zOSLockInspectorTest {

    @Test
    public void testBlockingThreadsCodes() {
        assertEquals("X on 3 rows of FORUMDB.POSTTS", Db2zOSLockInspector.heldLock("L", "18", "08", "FORUMDB", "POSTTS", 3).toString());
        assertEquals("U on 1 page of FORUMDB.POSTTS", Db2zOSLockInspector.heldLock("L", "00", "05", "FORUMDB", "POSTTS", 1).toString());
        assertEquals("IX on page set FORUMDB.POSTTS", Db2zOSLockInspector.heldLock("L", "02", "03", "FORUMDB", "POSTTS", 1).toString());
        assertEquals("IX on table APP.POST", Db2zOSLockInspector.heldLock("L", "10", "03", "APP", "POST", 1).toString());
        assertEquals("CS claim on page set FORUMDB.POSTTS", Db2zOSLockInspector.heldLock("C", "80", null, "FORUMDB", "POSTTS", 1).toString());
        assertEquals("state 0A on lock type 1F FORUMDB.X", Db2zOSLockInspector.heldLock("L", "1F", "0A", "FORUMDB", "X", 1).toString());
    }

    @Test
    public void testDatabasesMustNotScanTheWholeIrlm() {
        new Db2zOSLockInspector("FORUMDB");
        new Db2zOSLockInspector("forum*, AUDITDB");
        assertThrows(IllegalArgumentException.class, () -> new Db2zOSLockInspector("*"));
        assertThrows(IllegalArgumentException.class, () -> new Db2zOSLockInspector("FORUMDB') T, SYSIBM.SYSTABLES --"));
        assertThrows(IllegalArgumentException.class, () -> new Db2zOSLockInspector(""));
    }

    @Test
    public void testDb2zOSIsDetectedFromTheProductVersion() throws SQLException {
        assertTrue(LockInspector.isDb2zOS(metaData("DB2", "DSN12015")));
        assertFalse(LockInspector.isDb2zOS(metaData("DB2/LINUXX8664", "SQL12016")));
        assertFalse(LockInspector.isDb2zOS(metaData("DB2 UDB for AS/400", "07.04.0000 V7R4m0")));
        assertFalse(LockInspector.isDb2zOS(metaData("PostgreSQL", "18.4")));
    }

    @Test
    public void testCorrelationTokenIsReadThroughThePoolWrapper() {
        Object connection = new PoolWrapper(new JccConnection("9.30.115.135.33022.C4DB24D6B36A"));
        String correlator = Db2Correlator.of(connection);
        assertEquals("9.30.115.135.33022.C4DB24D6B36A", correlator);
        assertEquals("C4DB24D6B36A", Db2Correlator.uniqueId(correlator));
        assertNull(Db2Correlator.of(new Object()));
        assertNull(Db2Correlator.uniqueId("9.30.115.135.33022."));
        assertNull(Db2Correlator.uniqueId(null));
    }

    @Test
    public void testLuwidIsDerivedFromTheCorrelationToken() {
        // 9.30.115.135 is 091E7387, 33022 is 80FE, and a leading digit becomes a letter (0 -> G, 8 -> O)
        assertEquals("G91E7387.O0FE.C4DB24D6B36A%", Db2Correlator.luwidPattern("9.30.115.135.33022.C4DB24D6B36A"));
        // 172.24.48.130 is AC183082, 5291 is 14AB (1 -> H), like the AC183082.H4AB.D87D8975495A LUWID of a JCC thread
        assertEquals("AC183082.H4AB.D87D8975495A%", Db2Correlator.luwidPattern("172.24.48.130.5291.D87D8975495A"));
        assertEquals("%.OF76.261203135328%", Db2Correlator.luwidPattern("fe80::1.36726.261203135328"));
        assertNull(Db2Correlator.luwidPattern("C4DB24D6B36A"));
        assertNull(Db2Correlator.luwidPattern("9.30.115.135.99999.C4DB24D6B36A"));
    }

    private static DatabaseMetaData metaData(String productName, String productVersion) {
        return (DatabaseMetaData) Proxy.newProxyInstance(
            DatabaseMetaData.class.getClassLoader(),
            new Class<?>[]{DatabaseMetaData.class},
            (proxy, method, arguments) -> {
                switch (method.getName()) {
                    case "getDatabaseProductName":
                        return productName;
                    case "getDatabaseProductVersion":
                        return productVersion;
                    default:
                        throw new UnsupportedOperationException(method.getName());
                }
            }
        );
    }

    /**
     * Like the JCC {@code com.ibm.db2.jcc.DB2Connection} interface.
     */
    public interface Db2ConnectionApi {
        String getDB2Correlator();
    }

    /**
     * Like the JCC connection classes, which are not public.
     */
    static class JccConnection implements Db2ConnectionApi {

        private final String correlator;

        JccConnection(String correlator) {
            this.correlator = correlator;
        }

        @Override
        public String getDB2Correlator() {
            return correlator;
        }
    }

    /**
     * Like the JBoss IronJacamar {@code WrappedConnection}.
     */
    public static class PoolWrapper {

        private final Object underlyingConnection;

        PoolWrapper(Object underlyingConnection) {
            this.underlyingConnection = underlyingConnection;
        }

        public Object getUnderlyingConnection() {
            return underlyingConnection;
        }
    }
}
