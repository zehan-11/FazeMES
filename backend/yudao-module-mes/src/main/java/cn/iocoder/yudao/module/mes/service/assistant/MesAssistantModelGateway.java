package cn.iocoder.yudao.module.mes.service.assistant;

import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import javax.net.ssl.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/** Only administrators configure destinations. Requests pin validated DNS results and never follow redirects. */
@Service
public class MesAssistantModelGateway {
    private static final int MAX_RESPONSE_BYTES = 2 * 1024 * 1024;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final MesAssistantSecretStore secrets;
    private final String jevBaseUrl;
    private final int totalDeadlineMs;
    @Autowired private MesJevProxySettings jevProxySettings;
    @Autowired private MesModelNetworkSettings modelNetwork;
    private static final ScheduledExecutorService DEADLINES=Executors.newSingleThreadScheduledExecutor(task->{Thread thread=new Thread(task,"mes-model-deadline");thread.setDaemon(true);return thread;});
    public record Settings(String provider, String baseUrl, String model, String apiKey, boolean clearApiKey,
                           double temperature, int maxTokens, boolean enabled, Integer contextTokens) {
        public Settings(String provider, String baseUrl, String model, String apiKey, boolean clearApiKey,
                        double temperature, int maxTokens, boolean enabled) {
            this(provider, baseUrl, model, apiKey, clearApiKey, temperature, maxTokens, enabled, 8192);
        }
        @Override public String toString() { return "Settings[provider=" + provider + ", model=" + model + ", apiKey=<redacted>]"; }
    }
    private record Config(String provider, String baseUrl, String model, String ciphertext,
                          double temperature, int maxTokens, boolean enabled, int contextTokens) {}
    record Target(URI uri, InetAddress address, int port) {}

    public enum Purpose { KNOWLEDGE_CHAT, BUSINESS_INSIGHT, MODEL_CONNECTION_TEST, KNOWLEDGE_EMBEDDING, EMBEDDING_CONNECTION_TEST, JEV_TRIAGE, JEV_CONNECTION_TEST, OPS_DIAGNOSIS }
    @Autowired
    public MesAssistantModelGateway(JdbcTemplate jdbc, ObjectMapper json, MesAssistantSecretStore secrets) {
        this(jdbc,json,secrets,"https://api.typesafe.ai/v1",75_000);
    }
    MesAssistantModelGateway(JdbcTemplate jdbc,ObjectMapper json,MesAssistantSecretStore secrets,String jevBaseUrl,int totalDeadlineMs){
        this.jdbc=jdbc;this.json=json;this.secrets=secrets;this.jevBaseUrl=Objects.requireNonNull(jevBaseUrl);
        if(totalDeadlineMs<1||totalDeadlineMs>75_000)throw new IllegalArgumentException("Invalid transport deadline");this.totalDeadlineMs=totalDeadlineMs;
    }
    public Map<String, Object> status() {
        Config config = configuration(); boolean configured = configured(config);
        return Map.of("configured",configured,"provider",config==null?"none":config.provider(),
            "model",config==null?"":config.model(),"retrievalMode","lexical_bm25",
            "message",configured?"模型已配置；项目不设置计费与调用配额限制":"模型未启用或未配置完整；知识检索仍可独立使用");
    }

    public Map<String, Object> settings() {
        Config config = configuration();
        if (config == null) return Map.of("provider", "openai", "baseUrl", "https://api.openai.com/v1", "model", "",
                "apiKeyConfigured", false, "temperature", .2, "maxTokens", 1024, "enabled", false, "contextTokens", 8192);
        return Map.of("provider", config.provider(), "baseUrl", config.baseUrl(), "model", config.model(),
                "apiKeyConfigured", config.ciphertext() != null && !config.ciphertext().isBlank(),
                "temperature", config.temperature(), "maxTokens", config.maxTokens(), "enabled", config.enabled(), "contextTokens", config.contextTokens());
    }

    public Map<String, Object> save(Settings settings, long userId) {
        long tenant = TenantContextHolder.getRequiredTenantId();
        if (settings == null || settings.provider() == null || !Set.of("openai", "ollama").contains(settings.provider())) throw MesAssistantErrors.invalid("仅支持OpenAI兼容或Ollama接口");
        String model = settings.model() == null ? "" : settings.model().strip();
        if (!model.matches("[A-Za-z0-9][A-Za-z0-9._:/@+\\-]{0,199}")) throw MesAssistantErrors.invalid("模型名称无效");
        if (!Double.isFinite(settings.temperature()) || settings.temperature() < 0 || settings.temperature() > 1.5
                || settings.maxTokens() < 128 || settings.maxTokens() > 4096) throw MesAssistantErrors.invalid("温度需在0至1.5，输出长度需在128至4096");
        int contextTokens = settings.contextTokens() == null ? 8192 : settings.contextTokens();
        if (contextTokens < 2048 || contextTokens > 131072 || settings.maxTokens() > contextTokens - 512)
            throw MesAssistantErrors.invalid("上下文需在2048至131072，且至少比最大输出长度多512");
        String baseUrl = settings.baseUrl() == null ? "" : settings.baseUrl().strip().replaceAll("/+$", "");
        Target target = configuredTarget(baseUrl);
        Config existing = configuration();
        String secret = settings.apiKey() == null ? "" : settings.apiKey().strip();
        if (secret.length() > 4096 || !secret.matches("[\\x21-\\x7E]*")) throw MesAssistantErrors.invalid("API Key格式无效");
        if (settings.clearApiKey() && !secret.isEmpty()) throw MesAssistantErrors.invalid("清除API Key时请勿同时输入新密钥");
        String ciphertext = settings.clearApiKey() ? null : existing == null ? null : existing.ciphertext();
        if (!secret.isEmpty()) ciphertext = secrets.encrypt(secret, tenant);
        else if (ciphertext != null && existing != null && !Objects.equals(URI.create(existing.baseUrl()).getHost(), target.uri().getHost()))
            throw MesAssistantErrors.invalid("服务主机变更时需重新输入或明确清除API Key");
        jdbc.update("""
                INSERT INTO mes_assistant_model_config(tenant_id,provider,base_url,model_name,secret_ciphertext,temperature,max_tokens,enabled,updater,context_tokens)
                VALUES(?,?,?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE provider=VALUES(provider),base_url=VALUES(base_url),
                model_name=VALUES(model_name),secret_ciphertext=VALUES(secret_ciphertext),temperature=VALUES(temperature),
                max_tokens=VALUES(max_tokens),enabled=VALUES(enabled),updater=VALUES(updater),context_tokens=VALUES(context_tokens),update_time=CURRENT_TIMESTAMP
                """, tenant, settings.provider(), baseUrl, model, ciphertext, settings.temperature(), settings.maxTokens(), settings.enabled(), userId, contextTokens);
        return settings();
    }

    public Map<String, Object> testConnection() {
        Config config = configuration();
        if (!configured(config)) throw MesAssistantErrors.model("请先保存并启用完整模型配置");
        complete(Purpose.MODEL_CONNECTION_TEST,List.of(Map.of("role", "user", "content", "请仅回复OK，用于连接测试。")), 16);
        return Map.of("connected", true, "provider", config.provider(), "model", config.model(), "message", "连接成功，模型已返回真实响应");
    }

    public record EmbeddingSettings(String model, Integer dimensions, boolean enabled) {}
    public record EmbeddingSpace(String model, int dimensions, String spaceId) {}
    public record EmbeddingBatch(String model, int dimensions, String spaceId, List<List<Double>> vectors, int inputTokens) {
        @Override public String toString() { return "EmbeddingBatch[model=" + model + ", dimensions=" + dimensions + ", count=" + vectors.size() + "]"; }
    }

    private EmbeddingSettings embeddingConfiguration() {
        return jdbc.query("SELECT model_name,dimensions,enabled FROM mes_assistant_embedding_config WHERE tenant_id=?",
                (rs, index) -> new EmbeddingSettings(rs.getString(1), rs.getInt(2), rs.getBoolean(3)),
                TenantContextHolder.getRequiredTenantId()).stream().findFirst()
                .orElse(new EmbeddingSettings("text-embedding-3-small", 1536, false));
    }
    private static boolean embeddingConnectionReady(Config connection) {
        return connection != null && "openai".equals(connection.provider())
                && connection.ciphertext() != null && !connection.ciphertext().isBlank();
    }
    private static EmbeddingSpace embeddingSpace(EmbeddingSettings settings, Config connection) {
        if (!settings.enabled() || !embeddingConnectionReady(connection))
            throw MesAssistantErrors.model("Embedding未启用或OpenAI接口与密钥未配置完整");
        try {
            String identity = connection.baseUrl() + "\n" + settings.model() + "\n" + settings.dimensions();
            String id = HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(identity.getBytes(StandardCharsets.UTF_8)));
            return new EmbeddingSpace(settings.model(), settings.dimensions(), id);
        } catch (java.security.NoSuchAlgorithmException exception) { throw new IllegalStateException(exception); }
    }
    public EmbeddingSpace embeddingSpace() { return embeddingSpace(embeddingConfiguration(), configuration()); }
    public Map<String,Object> embeddingSettings() {
        var settings = embeddingConfiguration(); var connection = configuration();
        boolean ready = embeddingConnectionReady(connection);
        return Map.of("model", settings.model(), "dimensions", settings.dimensions(), "enabled", settings.enabled(),
                "connectionReady", ready, "configured", ready && settings.enabled(),
                "baseUrl", connection == null ? "" : connection.baseUrl());
    }
    public Map<String,Object> saveEmbeddingSettings(EmbeddingSettings settings, long userId) {
        String model = settings == null || settings.model() == null ? "" : settings.model().strip();
        if (!model.matches("[A-Za-z0-9][A-Za-z0-9._:/@+\\-]{0,199}") || settings.dimensions() == null
                || settings.dimensions() < 1 || settings.dimensions() > 4096)
            throw MesAssistantErrors.invalid("请填写有效的Embedding模型名称和1至4096的向量维度");
        if ((model.equals("text-embedding-3-small") && settings.dimensions() > 1536)
                || (model.equals("text-embedding-3-large") && settings.dimensions() > 3072))
            throw MesAssistantErrors.invalid("向量维度超过该Embedding模型支持的上限");
        if (settings.enabled() && !embeddingConnectionReady(configuration()))
            throw MesAssistantErrors.invalid("请先在模型配置中保存OpenAI兼容接口和API Key");
        jdbc.update("""
                INSERT INTO mes_assistant_embedding_config(tenant_id,model_name,dimensions,enabled,updater)
                VALUES(?,?,?,?,?) ON DUPLICATE KEY UPDATE model_name=VALUES(model_name),dimensions=VALUES(dimensions),
                enabled=VALUES(enabled),updater=VALUES(updater),update_time=CURRENT_TIMESTAMP
                """, TenantContextHolder.getRequiredTenantId(), model, settings.dimensions(), settings.enabled(), userId);
        return embeddingSettings();
    }
    public Map<String,Object> testEmbeddingConnection() {
        var result = embed(Purpose.EMBEDDING_CONNECTION_TEST, List.of("设备点检发现异常时，应按操作规程处理。"));
        return Map.of("connected", true, "model", result.model(), "dimensions", result.dimensions(),
                "vectorCount", result.vectors().size(), "inputTokens", result.inputTokens(),
                "message", "Embedding连接成功：已生成" + result.dimensions() + "维真实向量；仅发送测试文字。");
    }
    public EmbeddingBatch embed(List<String> inputs) { return embed(Purpose.KNOWLEDGE_EMBEDDING, inputs); }
    public EmbeddingBatch embed(List<String> inputs, String expectedSpaceId) {
        if (expectedSpaceId == null || expectedSpaceId.isBlank()) throw MesAssistantErrors.invalid("Embedding任务缺少模型版本");
        return embed(Purpose.KNOWLEDGE_EMBEDDING, inputs, expectedSpaceId);
    }
    private EmbeddingBatch embed(Purpose purpose, List<String> inputs) { return embed(purpose, inputs, null); }
    private EmbeddingBatch embed(Purpose purpose, List<String> inputs, String expectedSpaceId) {
        noTransaction();
        var settings = embeddingConfiguration(); var connection = configuration();
        var space = embeddingSpace(settings, connection);
        if (expectedSpaceId != null && !space.spaceId().equals(expectedSpaceId))
            throw MesAssistantErrors.model("Embedding配置已变更，请重新建立索引");
        if (inputs == null || inputs.isEmpty() || inputs.size() > 16)
            throw MesAssistantErrors.invalid("每批Embedding需包含1至16段文本");
        int total = 0;
        for (String input : inputs) {
            if (input == null || input.isBlank()) throw MesAssistantErrors.invalid("Embedding文本不能为空");
            int bytes = input.getBytes(StandardCharsets.UTF_8).length;
            if (bytes > 8192) throw MesAssistantErrors.invalid("单段Embedding文本超过保守输入上限，请缩小分块");
            total += bytes;
        }
        if (total > 65536) throw MesAssistantErrors.invalid("Embedding批次文本超过64KB，请减少批量");
        try {
            Target target = configuredTarget(connection.baseUrl());
            byte[] body = json.writeValueAsBytes(Map.of("model", settings.model(), "input", List.copyOf(inputs),
                    "dimensions", settings.dimensions(), "encoding_format", "float"));
            byte[] response = invoke(purpose, "EMBEDDING", connection.provider(), settings.model(), total, 0,
                    target, target.uri().getRawPath() + "/embeddings", body,
                    secrets.decrypt(connection.ciphertext(), TenantContextHolder.getRequiredTenantId()));
            var parsed = json.readTree(response);
            var vectors = decodeEmbeddings(parsed, inputs.size(), settings.dimensions());
            int tokens = parsed.path("usage").path("prompt_tokens").canConvertToInt()
                    ? Math.max(0, parsed.path("usage").path("prompt_tokens").intValue()) : 0;
            return new EmbeddingBatch(space.model(), space.dimensions(), space.spaceId(), vectors, tokens);
        } catch (cn.iocoder.yudao.framework.common.exception.ServiceException exception) { throw exception; }
        catch (Exception exception) { throw MesAssistantErrors.model("Embedding连接失败或返回的向量无效，请检查接口、模型名称和维度"); }
    }
    static List<List<Double>> decodeEmbeddings(JsonNode response, int count, int dimensions) {
        JsonNode data = response.path("data");
        if (!data.isArray() || data.size() != count) throw MesAssistantErrors.model("Embedding返回的向量数量不匹配");
        List<List<Double>> vectors = new ArrayList<>(Collections.nCopies(count, null));
        for (var item : data) {
            var position = item.path("index"); var vector = item.path("embedding");
            if (!position.isIntegralNumber() || !position.canConvertToInt() || position.intValue() < 0
                    || position.intValue() >= count || vectors.get(position.intValue()) != null
                    || !vector.isArray() || vector.size() != dimensions)
                throw MesAssistantErrors.model("Embedding返回的索引或向量维度不匹配");
            List<Double> values = new ArrayList<>(dimensions); double norm = 0;
            for (var coordinate : vector) {
                double value = coordinate.doubleValue();
                if (!coordinate.isNumber() || !Double.isFinite(value)) throw MesAssistantErrors.model("Embedding包含无效数值");
                values.add(value); norm += value * value;
            }
            if (!Double.isFinite(norm) || norm <= 0) throw MesAssistantErrors.model("Embedding返回了无效的零向量或溢出向量");
            vectors.set(position.intValue(), List.copyOf(values));
        }
        return List.copyOf(vectors);
    }

    public void reset() {
        long tenant = TenantContextHolder.getRequiredTenantId();
        jdbc.update("DELETE FROM mes_assistant_embedding_config WHERE tenant_id=?", tenant);
        jdbc.update("DELETE FROM mes_assistant_model_config WHERE tenant_id=?", tenant);
    }

    public String complete(List<Map<String, String>> messages) { return complete(Purpose.KNOWLEDGE_CHAT,messages,null); }
    public String complete(Purpose purpose,List<Map<String,String>> messages){if(purpose==null||!Set.of(Purpose.KNOWLEDGE_CHAT,Purpose.BUSINESS_INSIGHT).contains(purpose))throw MesAssistantErrors.invalid("模型用途无效");return complete(purpose,messages,null);}
    private String complete(Purpose purpose,List<Map<String, String>> messages, Integer outputLimit) {
        noTransaction();
        long tenant = TenantContextHolder.getRequiredTenantId();
        Config config = configuration();
        if (!configured(config)) throw MesAssistantErrors.model("模型未配置或未启用");
        Target target = configuredTarget(config.baseUrl());
        Map<String, Object> payload = new LinkedHashMap<>();
        int maxTokens = outputLimit == null ? config.maxTokens() : outputLimit;
        List<Map<String,String>> bounded=boundedMessages(messages,config.contextTokens()-maxTokens-256);
        payload.put("model", config.model()); payload.put("messages", bounded); payload.put("stream", false);
        if (config.provider().equals("ollama")) payload.put("options", Map.of("temperature", config.temperature(), "num_predict", maxTokens, "num_ctx", config.contextTokens()));
        else { payload.put("temperature", config.temperature()); payload.put("max_tokens", maxTokens); }
        String apiKey = secrets.decrypt(config.ciphertext(), tenant);
        try {
            String path = target.uri().getRawPath() + (config.provider().equals("ollama") ? "/api/chat" : "/chat/completions");
            byte[] response = invoke(purpose,"CHAT",config.provider(),config.model(),tokenUpperBound(bounded),maxTokens,target,path,json.writeValueAsBytes(payload),apiKey);
            var data = json.readTree(response);
            String content = config.provider().equals("ollama") ? data.path("message").path("content").asText("")
                    : data.path("choices").path(0).path("message").path("content").asText("");
            if (content.isBlank() || content.length() > 100_000) throw MesAssistantErrors.model("模型未返回有效文本");
            return content.strip();
        } catch (cn.iocoder.yudao.framework.common.exception.ServiceException exception) { throw exception; }
        catch (Exception exception) { throw MesAssistantErrors.model("模型连接失败或响应格式不兼容，请检查管理员配置和服务状态"); }
    }

    public record LocalDecision(String model, String output, int inputTokens, int outputTokens) {}

    /** An isolated local model. Never inherit the business assistant's URL, credentials or proxy. */
    public LocalDecision diagnoseOps(List<Map<String, String>> messages, Map<String, Object> schema) {
        noTransaction();
        String model = "qwen2.5:0.5b";
        Target target = validateTarget("http://127.0.0.1:11586");
        var bounded = boundedMessages(messages, 7000);
        var payload = Map.of("model", model, "messages", bounded, "stream", false, "format", schema,
                "options", Map.of("temperature", 0, "num_predict", 160, "num_ctx", 4096));
        try {
            byte[] bytes = invoke(Purpose.OPS_DIAGNOSIS, "CHAT", "ollama", model, tokenUpperBound(bounded),
                    160, target, "/api/chat", json.writeValueAsBytes(payload), "");
            var data = json.readTree(bytes);
            if (!data.path("done").asBoolean() || !model.equals(data.path("model").asText())
                    || data.path("eval_count").asInt() <= 0 || "length".equals(data.path("done_reason").asText())) {
                throw new IllegalArgumentException("Incomplete decision");
            }
            return new LocalDecision(model, data.path("message").path("content").asText(),
                    data.path("prompt_eval_count").asInt(), data.path("eval_count").asInt());
        } catch (Exception ignored) {
            throw MesAssistantErrors.model("本地运维模型暂不可用");
        }
    }

    /** Fixed server configuration; callers cannot submit a URL, key or price to the transport. */
    public byte[] evaluateJev(Purpose purpose,byte[] body){
        noTransaction();if(purpose==null||!Set.of(Purpose.JEV_TRIAGE,Purpose.JEV_CONNECTION_TEST).contains(purpose)||body==null||body.length>128*1024)throw MesAssistantErrors.invalid("Jev调用参数无效");long tenant=TenantContextHolder.getRequiredTenantId();
        var configs=jdbc.queryForList("SELECT model_name,secret_ciphertext,enabled FROM mes_insight_jev_config WHERE tenant_id=?",tenant);if(configs.isEmpty()||!Boolean.TRUE.equals(configs.get(0).get("enabled")))throw MesAssistantErrors.model("Jev尚未配置或启用");var config=configs.get(0);String model=Objects.toString(config.get("model_name"),"");
        try{var parsed=json.readTree(body);if(!parsed.isObject()||!model.equals(parsed.path("model").asText()))throw MesAssistantErrors.invalid("Jev模型配置已变更，请重试");String key=secrets.decrypt(Objects.toString(config.get("secret_ciphertext"),null),tenant);if(key.isBlank())throw MesAssistantErrors.model("Jev密钥未配置");Target target=configuredTarget(jevBaseUrl);return invoke(purpose,"JEV","typesafe",model,0,0,target,target.uri().getRawPath()+"/systemone",body,key);}
        catch(cn.iocoder.yudao.framework.common.exception.ServiceException ex){throw ex;}catch(Exception ex){throw MesAssistantErrors.model("Jev连接失败或响应无效，请检查配置；可继续手动建立异常");}
    }
    private static void noTransaction(){if(TransactionSynchronizationManager.isActualTransactionActive())throw MesAssistantErrors.model("模型调用前必须完成业务事务，请刷新后重试或联系管理员");}
    private byte[] invoke(Purpose purpose,String channel,String provider,String model,int inputUpper,int outputLimit,Target target,String path,byte[] body,String key){
        try {
            boolean localOps = purpose == Purpose.OPS_DIAGNOSIS;
            InetSocketAddress proxy=localOps ? null : "JEV".equals(channel)?(jevProxySettings==null?null:jevProxySettings.resolve(target.uri())):(modelNetwork==null?null:modelNetwork.proxyFor(target.uri()));
            Response response=post(target,path,body,key,localOps ? Math.min(20_000, totalDeadlineMs) : totalDeadlineMs,proxy);
            if("JEV".equals(channel)&&response.status==451)throw MesAssistantErrors.model("TypeSafe官方Jev拒绝当前网络地区访问（HTTP 451）。更换密钥或模型名无法解除地区限制，请使用服务商支持的接入地区或其他可直连的异常分流模型。");
            if(response.status!=200)throw MesAssistantErrors.model("模型服务返回HTTP "+response.status+"，请检查连接配置");
            JsonNode parsed=json.readTree(response.body);
            if(!("JEV".equals(channel)?validJev(body,parsed):"EMBEDDING".equals(channel)?parsed.path("data").isArray():validContent(parsed,provider)))throw MesAssistantErrors.model("模型未返回有效文本或响应格式不兼容");
            return response.body;
        } catch(cn.iocoder.yudao.framework.common.exception.ServiceException ex){throw ex;}
        catch(Exception ex){throw MesAssistantErrors.model("模型连接失败或响应格式不兼容，请检查管理员配置和服务状态");}
    }
    private boolean validJev(byte[] request,JsonNode response){try{cn.iocoder.yudao.module.mes.service.insight.MesJevProtocol.validate(json.readTree(request),response);return true;}catch(Exception ex){return false;}}
    private static boolean validContent(JsonNode data,String provider){JsonNode content="ollama".equals(provider)?data.path("message").path("content"):data.path("choices").path(0).path("message").path("content");return content.isTextual()&&!content.textValue().isBlank()&&content.textValue().length()<=100_000;}
    private static long elapsed(long start){return Math.max(0,TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start));}

    private Config configuration() {
        long tenant = TenantContextHolder.getRequiredTenantId();
        return jdbc.query("SELECT provider,base_url,model_name,secret_ciphertext,temperature,max_tokens,enabled,context_tokens FROM mes_assistant_model_config WHERE tenant_id=?",
                (rs, index) -> new Config(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getDouble(5), rs.getInt(6), rs.getBoolean(7), rs.getInt(8)), tenant).stream().findFirst().orElse(null);
    }

    int inputBudget() {
        Config config = configuration();
        return config == null ? 0 : config.contextTokens() - config.maxTokens() - 256;
    }

    /** UTF-8 bytes conservatively upper-bound byte-level tokenizer tokens; overhead covers message framing. */
    static int tokenUpperBound(List<Map<String, String>> messages) {
        long bytes = 0;
        for (var message : messages) bytes += message.getOrDefault("content", "").getBytes(StandardCharsets.UTF_8).length + 128L;
        return (int) Math.min(Integer.MAX_VALUE, bytes);
    }

    static List<Map<String, String>> boundedMessages(List<Map<String, String>> messages, int budget) {
        List<Map<String, String>> bounded = new ArrayList<>(messages);
        int keepFirst = !bounded.isEmpty() && bounded.get(0).get("role").equals("system") ? 1 : 0;
        while (tokenUpperBound(bounded) > budget && bounded.size() > keepFirst + 1) {
            bounded.remove(keepFirst);
            // Old exchanges are removed as a unit; never leave their assistant reply without its user question.
            while (bounded.size() > keepFirst + 1 && bounded.get(keepFirst).get("role").equals("assistant")) bounded.remove(keepFirst);
        }
        if (bounded.isEmpty() || tokenUpperBound(bounded) > budget)
            throw MesAssistantErrors.invalid("问题与必要资料超出模型上下文预算，请缩短问题、缩小知识范围或调整模型上下文/输出长度");
        return List.copyOf(bounded);
    }

    private static boolean configured(Config config) {
        return config != null && config.enabled() && !config.model().isBlank()
                && (config.provider().equals("ollama") || config.ciphertext() != null && !config.ciphertext().isBlank());
    }

    private Target configuredTarget(String url){return validateTarget(url,modelNetwork==null?uri->InetAddress.getAllByName(uri.getHost()):modelNetwork::resolve);}
    @FunctionalInterface interface AddressLookup { InetAddress[] resolve(URI uri) throws Exception; }
    static Target validateTarget(String baseUrl) {return validateTarget(baseUrl,uri->InetAddress.getAllByName(uri.getHost()));}
    static Target validateTarget(String baseUrl,AddressLookup lookup) {
        try {
            URI uri = URI.create(baseUrl);
            String host = uri.getHost();
            if (baseUrl.length() > 500 || host == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                    || !Set.of("http", "https").contains(uri.getScheme()) || !uri.getRawPath().matches("[A-Za-z0-9/_.~\\-]*")) throw new IllegalArgumentException();
            boolean local = host.equals("127.0.0.1");
            if (!local && !uri.getScheme().equals("https")) throw new IllegalArgumentException();
            InetAddress[] resolved = lookup.resolve(uri);
            if (resolved.length == 0) throw new IllegalArgumentException();
            for (InetAddress address : resolved) {
                if (!local && !MesModelNetworkSettings.isPublic(address)) throw new IllegalArgumentException();
            }
            int port = uri.getPort() == -1 ? uri.getScheme().equals("https") ? 443 : 80 : uri.getPort();
            if (port < 1 || port > 65535) throw new IllegalArgumentException();
            return new Target(uri, resolved[0], port);
        } catch (cn.iocoder.yudao.framework.common.exception.ServiceException exception){throw exception;}
        catch (Exception exception) { throw MesAssistantErrors.invalid("模型地址无效：仅允许HTTPS公共服务或127.0.0.1本地服务，禁止私网、metadata和URL凭据/查询参数"); }
    }

    record Response(int status,byte[] body) { }
    private static final class TransportFailure extends RuntimeException {
        final boolean maybeSent;final Integer status;
        TransportFailure(boolean maybeSent,Integer status){super("Bounded model transport failed");this.maybeSent=maybeSent;this.status=status;}
    }
    /** Bounded transport pins the public destination even through a local HTTP CONNECT tunnel. */
    private static Response post(Target target, String path, byte[] body, String apiKey,int totalDeadlineMs,InetSocketAddress proxy) {
        return exchange(target,"POST",path,body,apiKey,"application/json",totalDeadlineMs,proxy);
    }
    static Response exchange(Target target,String method,String path,byte[] body,String apiKey,String accept,int totalDeadlineMs,InetSocketAddress proxy) {
        Socket socket = new Socket();boolean maybeSent=false;Integer knownStatus=null;
        AtomicReference<Socket> current=new AtomicReference<>(socket);
        ScheduledFuture<?> deadline=DEADLINES.schedule(()->{try{current.get().close();}catch(IOException ignored){ }},totalDeadlineMs,TimeUnit.MILLISECONDS);
        try {
            // Connect to the address that passed validation; DNS is never resolved again by the HTTP transport.
            socket.connect(proxy==null?new InetSocketAddress(target.address(), target.port()):proxy, Math.min(10_000,totalDeadlineMs));
            socket.setSoTimeout(Math.min(60_000,totalDeadlineMs));
            if(proxy!=null){
                if(!target.uri().getScheme().equals("https"))throw MesAssistantErrors.model("模型代理仅允许HTTPS目标");
                String address=target.address().getHostAddress();String authority=(address.contains(":")?"["+address+"]":address)+":"+target.port();
                // No model key or request content is sent before the end-to-end TLS handshake.
                socket.getOutputStream().write(("CONNECT "+authority+" HTTP/1.1\r\nHost: "+authority+"\r\nProxy-Connection: keep-alive\r\n\r\n").getBytes(StandardCharsets.US_ASCII));socket.getOutputStream().flush();
                var tunnel=socket.getInputStream();String status=line(tunnel);int size=status.length();
                if(!status.matches("HTTP/1\\.[01] 200(?: .*|)"))throw MesAssistantErrors.model("模型系统HTTP代理未建立连接，请检查Clash是否运行、代理端口和当前节点");
                for(String header=line(tunnel);!header.isEmpty();header=line(tunnel)){size+=header.length();if(size>32768)throw new IOException();}
            }
            if (target.uri().getScheme().equals("https")) {
                SSLSocket tls = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                        .createSocket(socket, target.uri().getHost(), target.port(), true);
                var parameters = tls.getSSLParameters(); parameters.setEndpointIdentificationAlgorithm("HTTPS");
                if (!target.uri().getHost().matches("[0-9.]+")) parameters.setServerNames(List.of(new SNIHostName(target.uri().getHost())));
                tls.setSSLParameters(parameters); tls.setSoTimeout(Math.min(60_000,totalDeadlineMs));current.set(tls);tls.startHandshake(); socket = tls;
            }
            String authorization = apiKey.isEmpty() ? "" : "Authorization: Bearer " + apiKey + "\r\n";
            String headers = method + " " + (path.isEmpty() ? "/" : path) + " HTTP/1.1\r\nHost: " + target.uri().getHost() + ":" + target.port()
                    + "\r\nContent-Type: application/json\r\nAccept: " + accept + "\r\nConnection: close\r\n" + authorization
                    + "Content-Length: " + body.length + "\r\n\r\n";
            OutputStream output = socket.getOutputStream();maybeSent=true; output.write(headers.getBytes(StandardCharsets.US_ASCII)); output.write(body); output.flush();
            InputStream input = new BufferedInputStream(socket.getInputStream());
            String status = line(input); if (!status.matches("HTTP/1\\.[01] [0-9]{3}.*")) throw new IOException();
            int code = Integer.parseInt(status.substring(9, 12));
            knownStatus=code;
            Map<String, String> responseHeaders = new HashMap<>(); int headerSize = status.length();
            for (String value = line(input); !value.isEmpty(); value = line(input)) {
                headerSize += value.length(); if (headerSize > 32768) throw new IOException();
                int colon = value.indexOf(':'); if (colon <= 0) throw new IOException();
                responseHeaders.put(value.substring(0, colon).toLowerCase(Locale.ROOT), value.substring(colon + 1).strip());
            }
            if (responseHeaders.containsKey("content-encoding") && !responseHeaders.get("content-encoding").equalsIgnoreCase("identity")) throw new IOException();
            ByteArrayOutputStream response = new ByteArrayOutputStream();
            if ("chunked".equalsIgnoreCase(responseHeaders.get("transfer-encoding"))) {
                while (true) {
                    String lengthLine = line(input).split(";", 2)[0]; long count = Long.parseLong(lengthLine, 16);
                    if (count == 0) break;
                    if (count < 0 || count > MAX_RESPONSE_BYTES - response.size()) throw new IOException();
                    copy(input, response, (int) count); if (!line(input).isEmpty()) throw new IOException();
                }
            } else if (responseHeaders.containsKey("content-length")) {
                long count = Long.parseLong(responseHeaders.get("content-length"));
                if (count < 0 || count > MAX_RESPONSE_BYTES) throw new IOException(); copy(input, response, (int) count);
            } else {
                byte[] buffer = new byte[8192]; int count;
                while ((count = input.read(buffer)) != -1) {
                    if (response.size() + count > MAX_RESPONSE_BYTES) throw new IOException(); response.write(buffer, 0, count);
                }
            }
            return new Response(code,response.toByteArray());
        }catch(cn.iocoder.yudao.framework.common.exception.ServiceException exception){throw exception;}
        catch(Exception exception){if(proxy!=null&&!maybeSent)throw MesAssistantErrors.model("模型系统HTTP代理连接失败，请检查Clash是否运行、系统代理端口和当前节点；无需开启虚拟网卡");throw new TransportFailure(maybeSent,knownStatus);}
        finally {deadline.cancel(false);try{current.get().close();}catch(IOException ignored){ }try{socket.close();}catch(IOException ignored){ }}
    }

    private static String line(InputStream input) throws IOException {
        ByteArrayOutputStream result = new ByteArrayOutputStream(); int value;
        while ((value = input.read()) != -1) {
            if (value == '\n') return result.toString(StandardCharsets.US_ASCII).replaceFirst("\\r$", "");
            if (result.size() >= 8192) throw new IOException(); result.write(value);
        }
        throw new EOFException();
    }

    private static void copy(InputStream input, OutputStream output, int count) throws IOException {
        byte[] buffer = new byte[8192]; int left = count;
        while (left > 0) { int received = input.read(buffer, 0, Math.min(left, buffer.length)); if (received < 0) throw new EOFException(); output.write(buffer, 0, received); left -= received; }
    }
}
