-- Initial values only. Repeat lab migrations preserve thresholds, acknowledgements and history.
SET NAMES utf8mb4;
INSERT INTO infra_ops_alert_rule (tenant_id,name,metric,severity,conditions,enabled,creator,updater)
SELECT 1,d.title,d.kind,d.level_name,
       JSON_OBJECT('threshold',d.limit_value,'seconds',d.hold_seconds,'failures',d.bad_count,
                   'recoveries',d.good_count,'minimum',d.min_requests),b'1','ops','ops'
FROM (
    SELECT 'CPU 使用率过高' title, 'cpu' kind, 'WARN' level_name, 85 limit_value, 60 hold_seconds,
           1 bad_count, 3 good_count, 0 min_requests
    UNION ALL SELECT '内存使用率过高','memory','WARN',85,60,1,3,0
    UNION ALL SELECT '磁盘空间不足','disk','CRITICAL',90,0,1,2,0
    UNION ALL SELECT 'JVM 堆使用率过高','heap','CRITICAL',90,60,1,3,0
    UNION ALL SELECT 'GC 耗时占比过高','gcRatio','WARN',20,30,1,3,0
    UNION ALL SELECT '线程死锁','deadlocked','CRITICAL',0,0,1,2,0
    UNION ALL SELECT '连接池占用过高','poolUsage','WARN',90,30,1,3,0
    UNION ALL SELECT '接口 P95 过高','p95','WARN',2000,0,2,2,20
    UNION ALL SELECT '接口错误率过高','errorRate','CRITICAL',5,0,1,2,20
    UNION ALL SELECT '服务不可用','service','CRITICAL',0,0,3,3,0
) d
WHERE NOT EXISTS (SELECT 1 FROM infra_ops_alert_rule r WHERE r.tenant_id=1 AND r.metric=d.kind);
