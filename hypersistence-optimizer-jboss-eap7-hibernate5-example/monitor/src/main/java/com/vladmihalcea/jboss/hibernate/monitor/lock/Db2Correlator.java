package com.vladmihalcea.jboss.hibernate.monitor.lock;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;

/**
 * <code>Db2Correlator</code> reads the DRDA correlation token of a connection of the IBM Data Server Driver for JDBC
 * (JCC), {@code DB2Connection.getDB2Correlator()}, e.g., {@code 9.30.115.135.33022.C4DB24D6B36A}
 * ({@code ip.port.unique-id}).
 * <p>
 * Db2 for z/OS shows the same token in the {@code THREAD-INFO} of its lock timeout ({@code DSNT376I}) and deadlock
 * ({@code DSNT375I}) messages, and in the {@code -DISPLAY THREAD} output ({@code V442-CRTKN}), and its unique id is
 * the instance part of the thread LUWID. The JCC driver computes it when it connects, so reading it costs no
 * roundtrip.
 * <p>
 * The connection is usually wrapped by the connection pool (e.g., the JBoss IronJacamar {@code WrappedConnection}),
 * and the JCC classes are not visible to the application class loader in JBoss, so the token is read by reflection,
 * through {@code getUnderlyingConnection()}, and through the public {@code DB2Connection} interface, since the JCC
 * implementation classes are not public.
 *
 * @author Vlad Mihalcea
 */
final class Db2Correlator {

    private static final int MAX_WRAPPER_DEPTH = 8;

    private Db2Correlator() {
    }

    /**
     * Get the correlation token of the JCC connection behind the given connection.
     *
     * @param connection a JCC connection, or a connection pool wrapper of one
     * @return the correlation token, or {@code null} if it could not be resolved
     */
    static String of(Object connection) {
        Object current = connection;
        for (int depth = 0; depth < MAX_WRAPPER_DEPTH && current != null; depth++) {
            Object correlator = invoke(current, "getDB2Correlator");
            if (correlator != null) {
                return correlator.toString();
            }
            Object underlying = invoke(current, "getUnderlyingConnection");
            if (underlying == current) {
                return null;
            }
            current = underlying;
        }
        return null;
    }

    /**
     * Get the unique id of a correlation token, which is its last part, e.g., {@code C4DB24D6B36A} for
     * {@code 9.30.115.135.33022.C4DB24D6B36A}.
     *
     * @param correlator correlation token
     * @return the unique id, or {@code null} if the token doesn't end with one
     */
    static String uniqueId(String correlator) {
        if (correlator == null) {
            return null;
        }
        String uniqueId = correlator.substring(correlator.lastIndexOf('.') + 1).trim();
        return uniqueId.matches("[A-Za-z0-9]{8,}") ? uniqueId : null;
    }

    /**
     * Build the SQL {@code LIKE} pattern of the LUWID that Db2 derives from a TCP/IP correlation token: the IP address
     * and the port in hexadecimal, whose first digit is changed to a letter if it's 0 to 9 (0 becomes G, 9 becomes P),
     * followed by the unique id, e.g., {@code AC110001.OF76.261203135328%} for {@code 172.17.0.1.36726.261203135328}.
     * <p>
     * The unique id alone is not enough, since the JCC driver derives it from the connection time, so the
     * connections a pool opens in the same second share it. For an IPv6 address, only the port and the unique id are
     * matched.
     *
     * @param correlator correlation token
     * @return the LUWID pattern, or {@code null} if the token is not an {@code ip.port.unique-id} one
     */
    static String luwidPattern(String correlator) {
        String uniqueId = uniqueId(correlator);
        if (uniqueId == null || correlator.lastIndexOf('.') < 0) {
            return null;
        }
        String address = correlator.substring(0, correlator.lastIndexOf('.'));
        int portSeparator = address.lastIndexOf('.');
        if (portSeparator < 0) {
            return null;
        }
        int port;
        try {
            port = Integer.parseInt(address.substring(portSeparator + 1));
        } catch (NumberFormatException e) {
            return null;
        }
        if (port < 0 || port > 0xFFFF) {
            return null;
        }
        String luName = letterFirst(String.format("%04X", port));
        String[] ip = address.substring(0, portSeparator).split("\\.");
        if (ip.length == 4) {
            StringBuilder netId = new StringBuilder();
            for (String part : ip) {
                try {
                    int value = Integer.parseInt(part);
                    if (value < 0 || value > 255) {
                        return null;
                    }
                    netId.append(String.format("%02X", value));
                } catch (NumberFormatException e) {
                    return null;
                }
            }
            return letterFirst(netId.toString()) + "." + luName + "." + uniqueId + "%";
        }
        return "%." + luName + "." + uniqueId + "%";
    }

    private static String letterFirst(String hex) {
        char first = hex.charAt(0);
        return Character.isDigit(first) ? (char) ('G' + (first - '0')) + hex.substring(1) : hex;
    }

    private static Object invoke(Object target, String methodName) {
        Method method = publicMethod(target.getClass(), methodName);
        if (method == null) {
            return null;
        }
        try {
            return method.invoke(target);
        } catch (IllegalAccessException | InvocationTargetException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Find a public no-argument method declared by a public class or interface, since the JCC implementation
     * classes are package-private.
     */
    private static Method publicMethod(Class<?> type, String methodName) {
        Deque<Class<?>> types = new ArrayDeque<>();
        Set<Class<?>> visited = new HashSet<>();
        types.add(type);
        while (!types.isEmpty()) {
            Class<?> current = types.poll();
            if (!visited.add(current)) {
                continue;
            }
            if (Modifier.isPublic(current.getModifiers())) {
                try {
                    Method method = current.getDeclaredMethod(methodName);
                    if (Modifier.isPublic(method.getModifiers())) {
                        return method;
                    }
                } catch (NoSuchMethodException ignore) {
                    // look into the super types
                }
            }
            if (current.getSuperclass() != null) {
                types.add(current.getSuperclass());
            }
            for (Class<?> superInterface : current.getInterfaces()) {
                types.add(superInterface);
            }
        }
        return null;
    }
}
