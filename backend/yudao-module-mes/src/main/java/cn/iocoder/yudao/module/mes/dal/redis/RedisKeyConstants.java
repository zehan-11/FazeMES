package cn.iocoder.yudao.module.mes.dal.redis;

/**
 * MES Redis Key 枚举类
 *
 * @author 芋道源码
 */
public interface RedisKeyConstants {

    /**
     * 编码规则的缓存
     *
     * KEY 格式：mes:md:auto_code:{ruleId}:{cycleKey}
     * VALUE 数据格式：流水号自增
     */
    String AUTO_CODE = "mes:md:auto_code:";

    /**
     * 计量单位缓存的 Cache 名称
     *
     * 缓存名会在多租户环境下自动追加 :{tenantId}，并带 30 分钟过期时间
     * 使用 cacheNames = MD_UNIT_MEASURE + "#30m"
     */
    String MD_UNIT_MEASURE = "mes:md:unit_measure";

    /**
     * 物料分类缓存的 Cache 名称
     */
    String MD_ITEM_TYPE = "mes:md:item_type";

}
