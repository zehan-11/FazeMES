package cn.iocoder.yudao.module.mes.service.pro.kitting;

import cn.iocoder.yudao.module.mes.dal.dataobject.pro.kitting.MesProMaterialReservationDO;
import cn.iocoder.yudao.module.mes.dal.mysql.pro.kitting.KittingStockRow;
import cn.iocoder.yudao.module.mes.dal.mysql.pro.kitting.MesProKittingMapper.Amount;

import java.math.BigDecimal;
import java.util.*;

import static java.math.BigDecimal.ZERO;

/** Aggregate by stock first. Spare quantity in another lot must not cancel an over-reserved lot. */
final class ShortageTotals {
    private record Key(Long order, Long item) {}
    private final Map<Long, BigDecimal> free = new HashMap<>();
    private final Map<Key, BigDecimal> usable = new HashMap<>();

    void addStocks(List<KittingStockRow> stocks, List<MesProMaterialReservationDO> reservations) {
        Map<Long, Map<Long, BigDecimal>> byStock = new HashMap<>();
        for (var row : reservations) {
            byStock.computeIfAbsent(row.getMaterialStockId(), id -> new HashMap<>())
                    .merge(row.getWorkOrderId(), row.getQuantity(), BigDecimal::add);
        }
        for (var stock : stocks) {
            if (!stock.isEligible()) continue;
            var available = stock.getQuantity();
            for (var entry : byStock.getOrDefault(stock.getId(), Map.of()).entrySet()) {
                available = available.subtract(entry.getValue());
                usable.merge(new Key(entry.getKey(), stock.getItemId()),
                        entry.getValue().min(stock.getQuantity()), BigDecimal::add);
            }
            free.merge(stock.getItemId(), available.max(ZERO), BigDecimal::add);
        }
    }

    Set<Long> shortages(List<Amount> required, List<Amount> issued) {
        Map<Key, BigDecimal> net = new HashMap<>();
        for (var row : issued) net.put(new Key(row.orderId(), row.itemId()), row.quantity().max(ZERO));
        Set<Long> orders = new HashSet<>();
        for (var row : required) {
            var key = new Key(row.orderId(), row.itemId());
            var outstanding = row.quantity().subtract(net.getOrDefault(key, ZERO)).max(ZERO);
            var available = free.getOrDefault(row.itemId(), ZERO).add(usable.getOrDefault(key, ZERO));
            if (outstanding.compareTo(available) > 0) orders.add(row.orderId());
        }
        return orders;
    }
}
