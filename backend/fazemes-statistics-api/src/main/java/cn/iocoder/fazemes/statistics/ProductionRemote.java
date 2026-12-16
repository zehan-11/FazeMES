package cn.iocoder.fazemes.statistics;

import java.io.Serializable;
import java.math.BigDecimal;
import java.rmi.Remote;
import java.rmi.RemoteException;
import java.util.List;

/** Private network only. The caller's MES authorization is checked on every request. */
public interface ProductionRemote extends Remote {
    String NAME = "FazeProductionV1";

    record Day(String day, BigDecimal produced, BigDecimal qualified) implements Serializable {}
    record Report(BigDecimal produced, BigDecimal qualified, BigDecimal rejected,
                  long feedbackCount, List<Day> trend) implements Serializable {}
    record Order(long id, String code, String quantity, String quantityProduced,
                 String unitMeasureName) implements Serializable {}
    record Result(int code, Order data) implements Serializable {}

    Report summary(String authorization, long tenant, String date, long workshop, long station)
            throws RemoteException;

    Result workOrder(String authorization, long tenant, long id) throws RemoteException;
}
