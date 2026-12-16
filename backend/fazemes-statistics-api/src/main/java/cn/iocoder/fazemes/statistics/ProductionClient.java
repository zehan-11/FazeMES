package cn.iocoder.fazemes.statistics;

import java.io.IOException;
import java.io.Serializable;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.server.RMIClientSocketFactory;
import java.util.concurrent.TimeUnit;

public final class ProductionClient {
    private ProductionClient() {}

    public record TimeoutSockets() implements RMIClientSocketFactory, Serializable {
        @Override public Socket createSocket(String host, int port) throws IOException {
            Socket socket = new Socket();
            try {
                socket.connect(new InetSocketAddress(host, port), 1000);
                socket.setSoTimeout(3500);
                return socket;
            } catch (IOException e) {
                socket.close();
                throw e;
            }
        }
    }

    public static ProductionRemote connect(String host, int port) {
        return (ProductionRemote) Proxy.newProxyInstance(ProductionRemote.class.getClassLoader(),
                new Class<?>[]{ProductionRemote.class}, (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return switch (method.getName()) {
                    case "toString" -> "ProductionClient[" + host + "]";
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> proxy == args[0];
                };
            }
            long start = System.nanoTime();
            boolean ok = false;
            try {
                var registry = LocateRegistry.getRegistry(host, port, new TimeoutSockets());
                var remote = registry.lookup(ProductionRemote.NAME);
                Object value = method.invoke(remote, args);
                ok = true;
                return value;
            } catch (InvocationTargetException ex) {
                throw ex.getCause();
            } catch (ReflectiveOperationException | java.rmi.NotBoundException ex) {
                throw new RemoteException("Statistics lookup failed", ex);
            } finally {
                System.getLogger(ProductionClient.class.getName()).log(System.Logger.Level.INFO,
                        "RMI {0} ok={1} durationMs={2}", method.getName(), ok,
                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
            }
        });
    }
}
