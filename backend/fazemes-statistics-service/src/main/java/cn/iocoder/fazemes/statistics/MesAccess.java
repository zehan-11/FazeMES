package cn.iocoder.fazemes.statistics;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.rmi.RemoteException;
import java.time.Duration;

@Component
class MesAccess {
    private final String base;
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();

    MesAccess(@Value("${statistics.mes-url}") String base, ObjectMapper json) {
        this.base = base;
        this.json = json;
    }

    JsonNode get(String auth, long tenant, String path) throws RemoteException {
        if (tenant <= 0 || auth == null || !auth.startsWith("Bearer ") || auth.length() > 4096) {
            return json.createObjectNode().put("code", 401);
        }
        try {
            var request = HttpRequest.newBuilder(URI.create(base + path))
                    .header("Authorization", auth).header("tenant-id", Long.toString(tenant))
                    .timeout(Duration.ofSeconds(2)).GET().build();
            var result = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (result.statusCode() == 401 || result.statusCode() == 403) {
                return json.createObjectNode().put("code", result.statusCode());
            }
            if (result.statusCode() != 200) throw new RemoteException("MES unavailable");
            var body = json.readTree(result.body());
            if (body == null || !body.path("code").isIntegralNumber()) throw new RemoteException("Invalid MES response");
            return body;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new RemoteException("MES request interrupted");
        } catch (IOException | IllegalArgumentException ex) {
            throw new RemoteException("MES request failed");
        }
    }
}
