package cn.iocoder.fazemes.statistics;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.math.BigDecimal;
import java.rmi.AccessException;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StatisticsServiceTest {
    private JdbcTemplate jdbc;
    private MesAccess access;
    private StatisticsService service;
    private final ObjectMapper json = new ObjectMapper();

    @BeforeEach void init() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", ""));
        access = mock(MesAccess.class);
        service = new StatisticsService(jdbc, access);
    }

    @Test void workOrderPreservesDecimalsAndDistinguishesMissingAndDenied() throws Exception {
        when(access.get(anyString(), eq(1L), anyString())).thenReturn(
                json.readTree("""
                    {"code":0,"data":{"id":972915,"code":"TST-MFG-PROGRESS","quantity":"30.000000",
                    "quantityProduced":"5.000000","unitMeasureName":"件"}}
                    """), json.readTree("{\"code\":0,\"data\":null}"), json.readTree("{\"code\":403}"));
        var order = service.workOrder("access", 1, 972915);
        assertEquals("30.000000", order.data().quantity());
        assertEquals("5.000000", order.data().quantityProduced());
        assertEquals(order, json.readValue(json.writeValueAsString(order), ProductionRemote.Result.class));
        assertEquals(new ProductionRemote.Result(0, null), service.workOrder("access", 1, 999999999));
        assertEquals(new ProductionRemote.Result(403, null), service.workOrder("guest", 1, 972915));
    }

    @Test void reportFiltersDateTenantStationDeletedAndPending() throws Exception {
        when(access.get(anyString(), eq(1L), anyString())).thenReturn(json.readTree("{\"code\":0,\"data\":1}"));
        jdbc.execute("CREATE TABLE mes_md_workstation(id INT,workshop_id INT,tenant_id INT,deleted INT)");
        jdbc.execute("INSERT INTO mes_md_workstation VALUES(3,5,1,0),(4,5,1,0),(3,7,2,0)");
        jdbc.execute("""
                CREATE TABLE mes_pro_feedback(tenant_id INT,deleted INT,status INT,workstation_id INT,
                feedback_time TIMESTAMP, feedback_quantity DECIMAL(20,6),qualified_quantity DECIMAL(20,6),
                unqualified_quantity DECIMAL(20,6))
                """);
        jdbc.execute("""
                INSERT INTO mes_pro_feedback VALUES
                (1,0,4,3,'2026-12-16',100,92,8),(1,0,4,3,'2026-12-10',5,5,0),
                (1,0,4,3,'2026-12-09',10,10,0),(1,0,4,3,'2026-12-17',10,10,0),
                (1,0,3,3,'2026-12-16',50,0,0),(1,1,4,3,'2026-12-16',100,90,10),
                (2,0,4,3,'2026-12-16',100,90,10),(1,0,4,4,'2026-12-16',100,90,10)
                """);
        var report = service.summary("auth", 1, "2026-12-16", 5, 3);
        assertEquals(1, report.feedbackCount());
        assertEquals(2, report.trend().size());
        assertEquals("2026-12-10", report.trend().get(0).day());
        assertEquals(92, report.qualified().intValueExact());
        assertEquals(0, service.summary("auth", 1, "2026-12-16", 7, 3).feedbackCount());
    }

    @Test void scopeMismatchFailsBeforeSql() throws Exception {
        when(access.get(anyString(), anyLong(), anyString())).thenReturn(json.readTree("{\"code\":0,\"data\":2}"));
        assertThrows(AccessException.class, () -> service.summary("auth", 1, "2026-12-16", 0, 0));
    }

    @Test void duplicateDeliveryAndThresholdBoundary() {
        jdbc.execute("""
            CREATE TABLE mes_pro_event(event_id VARCHAR(100), tenant_id BIGINT,work_order_id BIGINT,
            event_type VARCHAR(32),source_code VARCHAR(128),quantity DECIMAL,qualified DECIMAL,rejected DECIMAL)
            """);
        jdbc.execute("""
            CREATE TABLE mes_pro_notification(event_id VARCHAR(100),kind VARCHAR(32),tenant_id BIGINT,
            work_order_id BIGINT,message VARCHAR(512),created_at TIMESTAMP,PRIMARY KEY(event_id,kind))
            """);
        jdbc.execute("""
            INSERT INTO mes_pro_event VALUES ('a',1,9,'FEEDBACK_FINISHED','A',100,92,8),
            ('b',1,9,'FEEDBACK_FINISHED','B',100,95,5),('c',1,9,'WORKORDER_FINISHED','C',NULL,NULL,NULL)
            """);
        var notices = new Notifications(jdbc, BigDecimal.valueOf(95));
        for (int i = 0; i < 2; i++) {
            notices.accept("a", ProductionMessaging.QUALITY);
            notices.accept("a", ProductionMessaging.ACTIVITY);
            notices.accept("b", ProductionMessaging.QUALITY);
            notices.accept("c", ProductionMessaging.ORDER);
        }
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM mes_pro_notification", Integer.class));
        assertEquals(1, notices.warnings(1, 9).size());
        assertTrue(notices.warnings(2, 9).isEmpty());
        assertTrue(notices.warnings(1, 9).get(0).contains("92.00%"));
    }
}
