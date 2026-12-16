package cn.iocoder.yudao.module.mes.service.pro.kitting;

import cn.iocoder.yudao.module.mes.dal.dataobject.pro.kitting.MesProMaterialReservationDO;
import cn.iocoder.yudao.module.mes.dal.mysql.pro.kitting.KittingStockRow;
import cn.iocoder.yudao.module.mes.dal.mysql.pro.kitting.MesProKittingMapper.Amount;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ShortageTotalsTest {
    private static Amount amount(long order, long item, String quantity) {
        return new Amount(order, item, new BigDecimal(quantity));
    }

    @Test
    void excludesIneligibleLotsAndClampsEachReservationBeforeSumming() {
        var totals = new ShortageTotals();
        var first = new KittingStockRow().setId(1L).setItemId(9L).setEligible(true).setQuantity(new BigDecimal("4"));
        var second = new KittingStockRow().setId(2L).setItemId(9L).setEligible(true).setQuantity(new BigDecimal("3"));
        var hold = new KittingStockRow().setId(3L).setItemId(9L).setEligible(false).setQuantity(BigDecimal.TEN);
        var reserved = new MesProMaterialReservationDO().setMaterialStockId(1L).setWorkOrderId(10L)
                .setItemId(9L).setQuantity(new BigDecimal("8"));
        totals.addStocks(List.of(first, second, hold), List.of(reserved));
        assertEquals(Set.of(12L), totals.shortages(List.of(amount(10, 9, "7"), amount(11, 9, "3"),
                amount(12, 9, "3.000001")), List.of()));
        assertEquals(Set.of(10L), totals.shortages(List.of(amount(10, 9, "7.000001")), List.of()));
    }

    @Test
    void countsAnOrderOnceAndClampsNetReturns() {
        var totals = new ShortageTotals();
        assertEquals(Set.of(), totals.shortages(List.of(), List.of()));
        var demand = List.of(amount(1, 2, "5"), amount(1, 3, "1"), amount(2, 2, "7"), amount(3, 2, "0"));
        var issues = List.of(amount(1, 2, "1"), amount(2, 2, "7"), amount(3, 2, "-1"));
        assertEquals(Set.of(1L), totals.shortages(demand, issues));
    }
}
