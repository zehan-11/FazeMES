package cn.iocoder.yudao.module.infra.service.ops;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class OpsMonitorTest {
    @Test
    void averagesOnlyObservedValuesAndDoesNotInventMissingIntervals() {
        var input = List.of(new OpsHistory.Point(1000, 18d), new OpsHistory.Point(15000, null),
                new OpsHistory.Point(55000, 22d), new OpsHistory.Point(60000, null),
                new OpsHistory.Point(180000, 0d));
        assertEquals(List.of(new OpsHistory.Point(0, 20d), new OpsHistory.Point(60000, null),
                new OpsHistory.Point(180000, 0d)), OpsHistory.group(input, 60));
    }

    @Test
    void emptyRedisKeyspaceIsNotAZeroPercentHitRate() {
        var info = new Properties();
        info.setProperty("used_memory", "4096");
        info.setProperty("connected_clients", "4");
        info.setProperty("keyspace_hits", "0");
        info.setProperty("keyspace_misses", "0");
        var metrics = new HashMap<String, Number>();
        OpsMonitor.addRedis(metrics, info);
        assertFalse(metrics.containsKey("redisHitRate"));
        info.setProperty("keyspace_hits", "3");
        info.setProperty("keyspace_misses", "1");
        OpsMonitor.addRedis(metrics, info);
        assertEquals(75d, metrics.get("redisHitRate"));
        assertEquals(4L, metrics.get("redisClients"));
    }
}
