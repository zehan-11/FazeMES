package cn.iocoder.fazemes.statistics;

import org.springframework.ws.server.endpoint.annotation.*;
import org.springframework.ws.soap.server.endpoint.annotation.FaultCode;
import org.springframework.ws.soap.server.endpoint.annotation.SoapFault;
import org.springframework.ws.transport.context.TransportContextHolder;
import org.springframework.ws.transport.http.HttpServletConnection;
import org.w3c.dom.Element;

import javax.xml.parsers.DocumentBuilderFactory;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.rmi.RemoteException;
import java.time.LocalDate;

@Endpoint
public class ProductionEndpoint {
    static final String NS = "urn:fazemes:production:v1";
    private final StatisticsService statistics;
    private final Notifications notifications;

    ProductionEndpoint(StatisticsService statistics, Notifications notifications) {
        this.statistics = statistics;
        this.notifications = notifications;
    }

    @SoapFault(faultCode = FaultCode.CLIENT)
    static class RequestFault extends RuntimeException {
        RequestFault(String message) { super(message); }
    }

    @SoapFault(faultCode = FaultCode.SERVER, faultStringOrReason = "Service unavailable")
    static class ServiceFault extends RuntimeException {}

    @PayloadRoots({
        @PayloadRoot(namespace = NS, localPart = "GetWorkOrderProgressRequest"),
        @PayloadRoot(namespace = NS, localPart = "GetQualityWarningRequest"),
        @PayloadRoot(namespace = NS, localPart = "GetProductionSummaryRequest")
    })
    @ResponsePayload
    public Element query(@RequestPayload Element input) {
        var connection = (HttpServletConnection) TransportContextHolder.getTransportContext().getConnection();
        var http = connection.getHttpServletRequest();
        String auth = http.getHeader("Authorization");
        try {
            long tenant = Long.parseLong(http.getHeader("tenant-id"));
            if (tenant <= 0 || auth == null) throw new RequestFault("Unauthorized");
            var doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument();
            String name = input.getLocalName().replace("Request", "Response");
            var output = doc.createElementNS(NS, name);
            doc.appendChild(output);
            if ("GetProductionSummaryResponse".equals(name)) {
                var day = LocalDate.parse(field(input, "date"));
                var result = statistics.summary(auth, tenant, day.toString(),
                        optionalId(input, "workshopId"), optionalId(input, "workstationId"));
                add(output, "produced", result.produced());
                add(output, "qualified", result.qualified());
                add(output, "rejected", result.rejected());
                add(output, "feedbackCount", result.feedbackCount());
                return output;
            }
            long id = Long.parseLong(field(input, "id"));
            if (id <= 0) throw new RequestFault("Invalid order ID");
            var result = statistics.workOrder(auth, tenant, id);
            if (result.code() == 401 || result.code() == 403) throw new RequestFault("Permission denied");
            if (result.code() != 0) throw new ServiceFault();
            var order = result.data();
            if (order == null) throw new RequestFault("Order not found");
            if ("GetQualityWarningResponse".equals(name)) {
                for (String warning : notifications.warnings(tenant, id)) add(output, "warning", warning);
            } else {
                add(output, "id", order.id());
                add(output, "code", order.code());
                add(output, "quantity", order.quantity());
                add(output, "quantityProduced", order.quantityProduced());
                add(output, "unitMeasureName", order.unitMeasureName());
                var plan = new BigDecimal(order.quantity());
                if (plan.signum() > 0) add(output, "percent", new BigDecimal(order.quantityProduced())
                        .movePointRight(2).divide(plan, 2, RoundingMode.HALF_UP));
            }
            return output;
        } catch (RequestFault ex) {
            throw ex;
        } catch (java.rmi.AccessException ex) {
            throw new RequestFault("Permission denied");
        } catch (NumberFormatException | java.time.DateTimeException ex) {
            throw new RequestFault("Invalid tenant, date or identifier");
        } catch (RemoteException | javax.xml.parsers.ParserConfigurationException
                 | org.springframework.dao.DataAccessException ex) {
            throw new ServiceFault();
        }
    }

    private static String field(Element root, String name) {
        var nodes = root.getElementsByTagNameNS(NS, name);
        if (nodes.getLength() != 1) throw new RequestFault("Missing or repeated " + name);
        return nodes.item(0).getTextContent().trim();
    }

    private static long optionalId(Element root, String name) {
        if (root.getElementsByTagNameNS(NS, name).getLength() == 0) return 0;
        long value = Long.parseLong(field(root, name));
        if (value <= 0) throw new RequestFault("Invalid ID");
        return value;
    }

    private static void add(Element output, String name, Object value) {
        var item = output.getOwnerDocument().createElementNS(NS, name);
        item.setTextContent(value instanceof BigDecimal decimal ? decimal.toPlainString() : value.toString());
        output.appendChild(item);
    }
}
