-- Explicit opt-in. No grants to existing roles. Menu IDs are reserved by this module.
SET NAMES utf8mb4;
START TRANSACTION;
INSERT INTO system_menu
    (id, name, permission, type, sort, parent_id, path, icon, component, component_name,
     status, visible, keep_alive, always_show, creator, updater, deleted)
SELECT m.id, m.name, m.permission, m.kind, m.sort_order, m.parent_id, m.route, m.icon, m.component,
       m.component_name, 0, b'1', b'0', b'0', 'ops', 'ops', b'0'
FROM (
    SELECT 981600 id, '智能运维中心' name, 'infra:ops:monitor' permission, 2 kind, 15 sort_order,
           2 parent_id, 'ops' route, 'ep:monitor' icon, 'infra/ops/index' component, 'InfraOps' component_name
    UNION ALL SELECT 981601, '查看日志', 'infra:ops:log', 3, 1, 981600, '', '', '', ''
    UNION ALL SELECT 981602, '性能分析', 'infra:ops:performance', 3, 2, 981600, '', '', '', ''
    UNION ALL SELECT 981603, '查看与确认告警', 'infra:ops:alert', 3, 3, 981600, '', '', '', ''
    UNION ALL SELECT 981604, '配置告警规则', 'infra:ops:rule', 3, 4, 981600, '', '', '', ''
    UNION ALL SELECT 981605, '使用运维助手', 'infra:ops:agent', 3, 5, 981600, '', '', '', ''
    UNION ALL SELECT 981606, '查看与导出报告', 'infra:ops:report', 3, 6, 981600, '', '', '', ''
) m
JOIN system_menu parent ON parent.id=2 AND parent.path='/infra' AND parent.deleted=b'0'
WHERE NOT EXISTS (SELECT 1 FROM system_menu old WHERE old.id=m.id AND old.permission=m.permission
                  AND old.path=m.route AND old.parent_id=m.parent_id AND old.deleted=b'0');
COMMIT;
