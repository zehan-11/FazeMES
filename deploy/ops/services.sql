-- Isolated lab registry. Targets are fixed in probe.py; no endpoint or password is stored in the registry.
SET NAMES utf8mb4;
INSERT INTO infra_ops_service
    (tenant_id,instance_id,name,check_type,target_ref,timeout_ms,interval_seconds,enabled,creator,updater)
VALUES
    (1,'ops-local-01:backend','MES 后端','HTTP','backend',2500,5,b'1','ops','ops'),
    (1,'ops-local-01:frontend','Web 前端','TCP','frontend',1500,5,b'1','ops','ops'),
    (1,'ops-local-01:mysql','MySQL','SQL','mysql',2500,5,b'1','ops','ops'),
    (1,'ops-local-01:redis','Redis','PING','redis',1500,5,b'1','ops','ops'),
    (1,'ops-local-01:demoRedis','Redis 演练实例','PING','demoRedis',1500,5,b'1','ops','ops'),
    (1,'ops-local-01:nginx','Nginx','HTTP','nginx',2500,5,b'0','ops','ops'),
    (1,'ops-local-01:rabbitmq','RabbitMQ','TCP','rabbitmq',1500,5,b'0','ops','ops'),
    (1,'ops-local-01:replica','MySQL 从库','SQL','replica',2500,5,b'0','ops','ops')
ON DUPLICATE KEY UPDATE id=id;
