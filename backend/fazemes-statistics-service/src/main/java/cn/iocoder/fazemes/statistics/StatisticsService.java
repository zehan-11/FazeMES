package cn.iocoder.fazemes.statistics;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.rmi.RemoteException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

@Service
class StatisticsService implements ProductionRemote {
    private final JdbcTemplate jdbc;
    private final MesAccess mes;

    StatisticsService(JdbcTemplate jdbc, MesAccess mes) {
        this.jdbc = jdbc;
        this.mes = mes;
    }

    @Override
    public Result workOrder(String auth, long tenant, long id) throws RemoteException {
        if (id <= 0) return new Result(400, null);
        var result = mes.get(auth, tenant, "/mes/pro/work-order/get?id=" + id);
        int code = result.get("code").intValue();
        if (code != 0) return new Result(code, null);
        var order = result.path("data");
        if (order.isNull()) return new Result(0, null);
        if (order.path("id").asLong() != id || !order.hasNonNull("quantity")
                || !order.hasNonNull("quantityProduced")) throw new RemoteException("Invalid order");
        return new Result(0, new Order(id, order.path("code").asText(),
                order.get("quantity").asText(), order.get("quantityProduced").asText(),
                order.path("unitMeasureName").asText("")));
    }

    @Override
    public Report summary(String auth, long tenant, String date, long workshop, long station)
            throws RemoteException {
        var access = mes.get(auth, tenant, "/mes/dashboard/statistics-scope");
        if (access.get("code").asInt() != 0 || access.path("data").asLong() != tenant) {
            throw new java.rmi.AccessException("Dashboard permission required");
        }
        var day = LocalDate.parse(date);
        var args = new ArrayList<Object>(List.of(tenant, day.minusDays(6).atStartOfDay(),
                day.plusDays(1).atStartOfDay()));
        String scope = "";
        if (station != 0) {
            scope += " AND f.workstation_id=?";
            args.add(station);
        }
        if (workshop != 0) {
            scope += " AND EXISTS (SELECT 1 FROM mes_md_workstation w WHERE w.id=f.workstation_id"
                    + " AND w.tenant_id=f.tenant_id AND w.deleted=0 AND w.workshop_id=?)";
            args.add(workshop);
        }
        var days = new ArrayList<Day>();
        var zero = java.math.BigDecimal.ZERO;
        var today = new Report(zero, zero, zero, 0, days);
        String sql = """
                SELECT DATE(f.feedback_time), SUM(f.feedback_quantity), SUM(f.qualified_quantity),
                       SUM(f.unqualified_quantity), COUNT(*)
                FROM mes_pro_feedback f WHERE f.tenant_id=? AND f.deleted=0 AND f.status=4
                  AND f.feedback_time>=? AND f.feedback_time<?
                """ + scope + " GROUP BY DATE(f.feedback_time) ORDER BY DATE(f.feedback_time)";
        try {
            return jdbc.query(sql, rs -> {
                Report report = today;
                while (rs.next()) {
                    String key = rs.getDate(1).toLocalDate().toString();
                    var produced = rs.getBigDecimal(2);
                    var qualified = rs.getBigDecimal(3);
                    days.add(new Day(key, produced, qualified));
                    if (date.equals(key)) report = new Report(produced, qualified,
                            rs.getBigDecimal(4), rs.getLong(5), days);
                }
                return report;
            }, args.toArray());
        } catch (org.springframework.dao.DataAccessException ex) {
            throw new RemoteException("Statistics unavailable");
        }
    }
}
