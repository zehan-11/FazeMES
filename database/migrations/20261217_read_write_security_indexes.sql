-- 2026-12-17
-- Database optimization for the read/write separation work:
--   * tenant-aware composite indexes for the MES list queries routed to the replica
--   * no data changes and no destructive statements
-- The local migration runner records this file in fazemes_schema_migration and applies
-- it once. Replication carries the DDL to the managed replica.
USE `yudao_mes`;
SET NAMES utf8mb4;

-- Work-order page: status (equality) and request_date (range), always scoped by tenant
-- and the MyBatis-Plus logical-delete column.
ALTER TABLE `mes_pro_work_order`
    ADD INDEX `idx_wo_tenant_status_request` (`tenant_id`, `deleted`, `status`, `request_date`),
    ADD INDEX `idx_wo_tenant_request` (`tenant_id`, `deleted`, `request_date`);

-- Task page and task lookup by work order.
ALTER TABLE `mes_pro_task`
    ADD INDEX `idx_task_tenant_status_create` (`tenant_id`, `deleted`, `status`, `create_time`),
    ADD INDEX `idx_task_tenant_workorder` (`tenant_id`, `deleted`, `work_order_id`);

-- Feedback page filters by work order, status and feedback time.
ALTER TABLE `mes_pro_feedback`
    ADD INDEX `idx_feedback_tenant_workorder_status` (`tenant_id`, `deleted`, `work_order_id`, `status`),
    ADD INDEX `idx_feedback_tenant_time` (`tenant_id`, `deleted`, `feedback_time`);
