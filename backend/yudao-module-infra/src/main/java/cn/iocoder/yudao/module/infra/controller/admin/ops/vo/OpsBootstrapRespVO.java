package cn.iocoder.yudao.module.infra.controller.admin.ops.vo;

import java.util.List;

/** 仅返回检查结果与当前账号的运维权限，不暴露连接配置和库表名称。 */
public record OpsBootstrapRespVO(String instanceId, long checkedAt, boolean databaseAvailable,
                                 boolean redisAvailable, int readyTables, int expectedTables,
                                 List<String> permissions) {
}
