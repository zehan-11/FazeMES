package cn.iocoder.fazemes.statistics;

import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.io.ObjectInputFilter;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;

@SpringBootApplication
@EnableScheduling
public class StatisticsApplication {
    private Registry registry;
    private ProductionRemote exported;

    public static void main(String[] args) {
        SpringApplication.run(StatisticsApplication.class, args);
    }

    @Bean
    ApplicationRunner bind(StatisticsService service,
            @Value("${statistics.registry-port:1099}") int registryPort,
            @Value("${statistics.object-port:1100}") int objectPort) {
        return args -> {
            registry = LocateRegistry.createRegistry(registryPort);
            // Only primitive arguments and strings are accepted by this contract.
            var stub = UnicastRemoteObject.exportObject(service, objectPort,
                    new ProductionClient.TimeoutSockets(), null,
                    ObjectInputFilter.Config.createFilter("maxdepth=4;maxrefs=12;java.lang.String;!*"));
            exported = service;
            registry.rebind(ProductionRemote.NAME, stub);
        };
    }

    @PreDestroy
    void close() throws java.rmi.NoSuchObjectException {
        if (exported != null) UnicastRemoteObject.unexportObject(exported, true);
        if (registry != null) UnicastRemoteObject.unexportObject(registry, true);
    }
}
