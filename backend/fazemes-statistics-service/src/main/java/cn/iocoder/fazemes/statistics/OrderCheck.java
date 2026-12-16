package cn.iocoder.fazemes.statistics;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Independent Java client. Read a short-lived MES token only from stdin. */
public final class OrderCheck {
    private OrderCheck() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 5) throw new IllegalArgumentException("host registryPort tenantId orderId newJsonPath");
        String token = System.console() == null
                ? new BufferedReader(new InputStreamReader(System.in)).readLine()
                : new String(System.console().readPassword("MES access token: "));
        if (token == null || token.isBlank()) throw new IllegalArgumentException("Token required");
        var client = ProductionClient.connect(args[0], Integer.parseInt(args[1]));
        var result = client.workOrder("Bearer " + token, Long.parseLong(args[2]), Long.parseLong(args[3]));
        var json = new ObjectMapper();
        var file = Path.of(args[4]);
        Files.write(file, json.writeValueAsBytes(result), StandardOpenOption.CREATE_NEW);
        if (!result.equals(json.readValue(file.toFile(), ProductionRemote.Result.class))) {
            throw new IllegalStateException("JSON round trip mismatch");
        }
        System.out.println("code=" + result.code() + " found=" + (result.data() != null) + " JSON verified");
    }
}
