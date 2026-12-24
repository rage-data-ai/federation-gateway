package com.cmcc.cmdevops.security.federation.config;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "federation")
public class FederationProperties {

    private final Trino trino = new Trino();
    private final Security security = new Security();
    private final Quota quota = new Quota();
    private final Cache cache = new Cache();
    private final Vector vector = new Vector();
    private final Llm llm = new Llm();
    private final Ask ask = new Ask();
    private final Cors cors = new Cors();
    private final R2rml r2rml = new R2rml();
    private Map<String, Catalog> catalogs = new LinkedHashMap<>();
    private Map<String, String> kafkaMappings = new LinkedHashMap<>();
    private int maxRows = 10_000;
    private String ontologyStore = "data/tdb2";
    /** 本体版本快照目录；空则默认为 ontologyStore 同级 ontology-versions */
    private String ontologyVersions = "";
    private final Repository repository = new Repository();

    public Trino getTrino() {
        return trino;
    }

    public Security getSecurity() {
        return security;
    }

    public Quota getQuota() {
        return quota;
    }

    public Cache getCache() {
        return cache;
    }

    public Vector getVector() {
        return vector;
    }

    public Llm getLlm() {
        return llm;
    }

    public Ask getAsk() {
        return ask;
    }

    public R2rml getR2rml() {
        return r2rml;
    }

    public Cors getCors() {
        return cors;
    }

    public Map<String, Catalog> getCatalogs() {
        return catalogs;
    }

    public void setCatalogs(Map<String, Catalog> catalogs) {
        this.catalogs = catalogs;
    }

    public Map<String, String> getKafkaMappings() {
        return kafkaMappings;
    }

    public void setKafkaMappings(Map<String, String> kafkaMappings) {
        this.kafkaMappings = kafkaMappings;
    }

    public int getMaxRows() {
        return maxRows;
    }

    public void setMaxRows(int maxRows) {
        this.maxRows = maxRows;
    }

    public String getOntologyStore() {
        return ontologyStore;
    }

    public void setOntologyStore(String ontologyStore) {
        this.ontologyStore = ontologyStore;
    }

    public String getOntologyVersions() {
        return ontologyVersions;
    }

    public void setOntologyVersions(String ontologyVersions) {
        this.ontologyVersions = ontologyVersions == null ? "" : ontologyVersions;
    }

    public Repository getRepository() {
        return repository;
    }

    /** 网关自己的配置库，替代 data/*.json。须通过 FEDERAL_DB_URL 等环境变量或配置文件提供。 */
    public static class Repository {
        private String url = "";
        private String username = "";
        private String password = "";

        public String getUrl() {
            return url;
        }

        public void setUrl(String url) {
            this.url = url;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }
    }

    public static class Trino {
        private String url = "jdbc:trino://localhost:8081";
        private String user = "federation";
        private String password = "";
        private int queryTimeoutSeconds = 120;

        public String getUrl() {
            return url;
        }

        public void setUrl(String url) {
            this.url = url;
        }

        public String getUser() {
            return user;
        }

        public void setUser(String user) {
            this.user = user;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }

        public int getQueryTimeoutSeconds() {
            return queryTimeoutSeconds;
        }

        public void setQueryTimeoutSeconds(int queryTimeoutSeconds) {
            this.queryTimeoutSeconds = queryTimeoutSeconds;
        }
    }

    public static class Security {
        /** 鉴权始终开启；保留字段仅为兼容旧配置，设为 false 也会被忽略。 */
        private boolean enabled = true;
        /**
         * 允许仓库示例弱令牌（{@code demo-token}/{@code reader-token}）启动。
         * 生产必须为 false，并通过环境变量注入强随机 token。
         */
        private boolean allowInsecureDefaults = false;
        /**
         * 是否开放自助注册（管理员已存在之后）。生产默认 false，由管理员在控制台建号。
         */
        private boolean registrationOpen = false;
        /**
         * 敏感字段落库主密钥（AES）。环境变量 {@code FEDERATION_SECRETS_KEY}：
         * 32 字节 url-safe base64，或任意口令（SHA-256 派生）。空则不加密（仅本地）。
         */
        private String secretsKey = "";
        /** 用户名 → Bearer token（兼容旧配置；未单独配 roles 时默认仅 QUERY） */
        private Map<String, String> tokens = new LinkedHashMap<>();
        /** 用户名 → 逗号分隔角色，如 QUERY 或 QUERY,ADMIN */
        private Map<String, String> roles = new LinkedHashMap<>();
        /**
         * 用户名 → 可访问 catalog（逗号分隔或 {@code *}）。非空时启用资源 ACL；
         * 未列出的用户无任何 catalog；ADMIN 角色绕过。
         */
        private Map<String, String> catalogs = new LinkedHashMap<>();
        /**
         * 用户名 → 行级规则，逗号分隔 {@code catalog.schema.table: predicate}。
         * 例：{@code reader: mysql_shop.public.orders:tenant_id = 'acme'}
         */
        private Map<String, String> rowFilters = new LinkedHashMap<>();
        /**
         * 吊销 denylist 持久化路径。空则仅进程内存；非空则读写该文件（多实例可挂共享卷）。
         * 例：{@code /var/lib/federation/revoked-tokens.tsv}
         */
        private String revocationStorePath = "";
        /**
         * Redis URI 优先于文件 denylist（多实例推荐）。例：{@code redis://localhost:6379/0}
         */
        private String revocationRedisUri = "";
        /**
         * OIDC back-channel logout 共享密钥。非空时 {@code POST /api/v1/auth/backchannel-logout}
         * 可用 {@code X-Backchannel-Secret} 头代替 ADMIN Bearer。
         */
        private String backchannelLogoutSecret = "";
        /** 本地账号登录会话的有效期（小时）。有请求时自动续期，闲置超过这个时长需要重新登录。 */
        private int sessionTtlHours = 24;
        /**
         * 启动时保证存在的本地管理员。两项都非空且该用户名还没有账号时创建；
         * 账号已存在则不动（不会覆盖在控制台改过的密码）。
         */
        private String adminUsername = "";
        private String adminPassword = "";
        private final Jwt jwt = new Jwt();

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isAllowInsecureDefaults() {
            return allowInsecureDefaults;
        }

        public void setAllowInsecureDefaults(boolean allowInsecureDefaults) {
            this.allowInsecureDefaults = allowInsecureDefaults;
        }

        public boolean isRegistrationOpen() {
            return registrationOpen;
        }

        public void setRegistrationOpen(boolean registrationOpen) {
            this.registrationOpen = registrationOpen;
        }

        public String getSecretsKey() {
            return secretsKey;
        }

        public void setSecretsKey(String secretsKey) {
            this.secretsKey = secretsKey == null ? "" : secretsKey;
        }

        public Map<String, String> getTokens() {
            return tokens;
        }

        public void setTokens(Map<String, String> tokens) {
            this.tokens = tokens;
        }

        public Map<String, String> getRoles() {
            return roles;
        }

        public void setRoles(Map<String, String> roles) {
            this.roles = roles == null ? new LinkedHashMap<>() : roles;
        }

        public Map<String, String> getCatalogs() {
            return catalogs;
        }

        public void setCatalogs(Map<String, String> catalogs) {
            this.catalogs = catalogs == null ? new LinkedHashMap<>() : catalogs;
        }

        public Map<String, String> getRowFilters() {
            return rowFilters;
        }

        public void setRowFilters(Map<String, String> rowFilters) {
            this.rowFilters = rowFilters == null ? new LinkedHashMap<>() : rowFilters;
        }

        public String getRevocationStorePath() {
            return revocationStorePath;
        }

        public void setRevocationStorePath(String revocationStorePath) {
            this.revocationStorePath = revocationStorePath == null ? "" : revocationStorePath;
        }

        public String getRevocationRedisUri() {
            return revocationRedisUri;
        }

        public void setRevocationRedisUri(String revocationRedisUri) {
            this.revocationRedisUri = revocationRedisUri == null ? "" : revocationRedisUri;
        }

        public String getBackchannelLogoutSecret() {
            return backchannelLogoutSecret;
        }

        public void setBackchannelLogoutSecret(String backchannelLogoutSecret) {
            this.backchannelLogoutSecret = backchannelLogoutSecret == null ? "" : backchannelLogoutSecret;
        }

        public int getSessionTtlHours() {
            return sessionTtlHours;
        }

        public void setSessionTtlHours(int sessionTtlHours) {
            this.sessionTtlHours = sessionTtlHours;
        }

        public String getAdminUsername() {
            return adminUsername;
        }

        public void setAdminUsername(String adminUsername) {
            this.adminUsername = adminUsername == null ? "" : adminUsername;
        }

        public String getAdminPassword() {
            return adminPassword;
        }

        public void setAdminPassword(String adminPassword) {
            this.adminPassword = adminPassword == null ? "" : adminPassword;
        }

        public Jwt getJwt() {
            return jwt;
        }
    }

    /** 可选：校验外部 IdP 签发的 JWT（issuer-uri 非空时启用）。 */
    public static class Jwt {
        private String issuerUri = "";
        private String rolesClaim = "roles";

        public String getIssuerUri() {
            return issuerUri;
        }

        public void setIssuerUri(String issuerUri) {
            this.issuerUri = issuerUri == null ? "" : issuerUri;
        }

        public String getRolesClaim() {
            return rolesClaim;
        }

        public void setRolesClaim(String rolesClaim) {
            this.rolesClaim = rolesClaim == null || rolesClaim.isBlank() ? "roles" : rolesClaim;
        }

        public boolean isEnabled() {
            return !issuerUri.isBlank();
        }
    }

    public static class Quota {
        private int maxRequestsPerMinute = 120;

        public int getMaxRequestsPerMinute() {
            return maxRequestsPerMinute;
        }

        public void setMaxRequestsPerMinute(int maxRequestsPerMinute) {
            this.maxRequestsPerMinute = maxRequestsPerMinute;
        }
    }

    public static class Cache {
        private boolean enabled = true;
        private int ttlSeconds = 30;
        private int maxSize = 256;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getTtlSeconds() {
            return ttlSeconds;
        }

        public void setTtlSeconds(int ttlSeconds) {
            this.ttlSeconds = ttlSeconds;
        }

        public int getMaxSize() {
            return maxSize;
        }

        public void setMaxSize(int maxSize) {
            this.maxSize = maxSize;
        }
    }

    public static class Vector {
        private int defaultK = 10;
        private String milvusUri = "";
        /** 空则不带鉴权头；开启 Milvus auth 时填用户名（默认常见为 root）。 */
        private String milvusUsername = "";
        private String milvusPassword = "";

        public int getDefaultK() {
            return defaultK;
        }

        public void setDefaultK(int defaultK) {
            this.defaultK = defaultK;
        }

        public String getMilvusUri() {
            return milvusUri;
        }

        public void setMilvusUri(String milvusUri) {
            this.milvusUri = milvusUri;
        }

        public String getMilvusUsername() {
            return milvusUsername;
        }

        public void setMilvusUsername(String milvusUsername) {
            this.milvusUsername = milvusUsername;
        }

        public String getMilvusPassword() {
            return milvusPassword;
        }

        public void setMilvusPassword(String milvusPassword) {
            this.milvusPassword = milvusPassword;
        }
    }

    public static class Llm {
        /** dashscope（默认问数）/ openai / anthropic；均由 AgentScope 客户端实现。空值由启动默认值补齐。 */
        private String protocol = "";
        private String baseUrl = "";
        private String apiKey = "";
        private String model = "";
        private double temperature = 0.0;
        private int maxTokens = 8192;
        private int timeoutSeconds = 180;

        public boolean isConfigured() {
            if (model.isBlank()) {
                return false;
            }
            // DashScope 可用官方默认端点，不必填 baseUrl
            if ("dashscope".equalsIgnoreCase(protocol)) {
                return true;
            }
            return !baseUrl.isBlank();
        }

        public String getProtocol() {
            return protocol;
        }

        public void setProtocol(String protocol) {
            this.protocol = protocol;
        }

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl == null ? "" : baseUrl;
        }

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey == null ? "" : apiKey;
        }

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            this.model = model == null ? "" : model;
        }

        public double getTemperature() {
            return temperature;
        }

        public void setTemperature(double temperature) {
            this.temperature = temperature;
        }

        public int getMaxTokens() {
            return maxTokens;
        }

        public void setMaxTokens(int maxTokens) {
            this.maxTokens = maxTokens;
        }

        public int getTimeoutSeconds() {
            return timeoutSeconds;
        }

        public void setTimeoutSeconds(int timeoutSeconds) {
            this.timeoutSeconds = timeoutSeconds;
        }
    }

    public static class Cors {
        private String allowedOrigins =
                "http://localhost:5173,http://127.0.0.1:5173,http://localhost:18080,http://127.0.0.1:18080";

        public String getAllowedOrigins() {
            return allowedOrigins;
        }

        public void setAllowedOrigins(String allowedOrigins) {
            this.allowedOrigins = allowedOrigins == null ? "" : allowedOrigins;
        }
    }

    public static class Ask {
        /** get_business_context 置信度低于该值时升级到多轮工具检索 */
        private double minConfidence = 0.5;
        private int maxPathDepth = 4;
        private int sampleRows = 3;
        private int resultPreviewRows = 50;
        /**
         * 对话记忆窗口：带入模型的最近 history 条数（user+assistant 消息合计）。
         * 0 表示不截断。单节点可在 llm_chat.config.memoryWindowTurns 覆盖；开始节点不配记忆。
         */
        private int historyWindowTurns = 12;
        /**
         * 同时进行的问数 / 预览 SSE 上限（进程内信号量）。超限返回 429。
         */
        private int maxConcurrent = 32;
        /**
         * OpenAI 兼容 embeddings 端点（NIM / 自建）。空则使用本地哈希嵌入。
         * 例：{@code https://integrate.api.nvidia.com/v1} 或完整 {@code .../v1/embeddings}
         */
        private String embedEndpoint = "";
        private String embedApiKey = "";
        private String embedModel = "";
        /** 术语向量落盘目录；空则默认为 ontologyStore 同级 ontology-embeddings */
        private String embedCacheDir = "";
        /**
         * 术语向量持久化后端（默认必存，无 semantic-enable 开关）：{@code file}（仅落盘）、
         * {@code jdbc}（仅联邦库）、{@code both}（JDBC 优先加载，双写）。
         */
        private String embedStore = "both";
        /**
         * 可选 Postgres + pgvector JDBC URL（ANN 加速，不是「是否存向量」开关）。
         * 空则禁用 pgvector，问数仍用默认 JDBC/落盘索引。
         * 例：{@code jdbc:postgresql://localhost:5432/ontology}
         */
        private String pgvectorUrl = "";
        private String pgvectorUsername = "";
        private String pgvectorPassword = "";
        /** pgvector 列维度；须与真实嵌入模型维度一致（默认 256，仅作占位）。 */
        private int pgvectorDimensions = 256;
        /**
         * ANN 索引：{@code none}/{@code exact}（精确扫描）、{@code ivfflat}、{@code hnsw}（默认）。
         * 创建失败自动降级为精确扫描，不影响问数。
         */
        private String pgvectorIndex = "hnsw";
        private int pgvectorIvfflatLists = 100;
        private int pgvectorHnswM = 16;
        private int pgvectorHnswEfConstruction = 64;
        /** 未短路时交给 insight 的「问题 + SQL」示例条数 */
        private int fewShotTopK = 3;

        public double getMinConfidence() {
            return minConfidence;
        }

        public void setMinConfidence(double minConfidence) {
            this.minConfidence = minConfidence;
        }

        public int getMaxPathDepth() {
            return maxPathDepth;
        }

        public void setMaxPathDepth(int maxPathDepth) {
            this.maxPathDepth = maxPathDepth;
        }

        public int getSampleRows() {
            return sampleRows;
        }

        public void setSampleRows(int sampleRows) {
            this.sampleRows = sampleRows;
        }

        public int getResultPreviewRows() {
            return resultPreviewRows;
        }

        public void setResultPreviewRows(int resultPreviewRows) {
            this.resultPreviewRows = resultPreviewRows;
        }

        public int getHistoryWindowTurns() {
            return historyWindowTurns;
        }

        public void setHistoryWindowTurns(int historyWindowTurns) {
            this.historyWindowTurns = Math.max(0, historyWindowTurns);
        }

        public int getMaxConcurrent() {
            return maxConcurrent;
        }

        public void setMaxConcurrent(int maxConcurrent) {
            this.maxConcurrent = Math.max(1, maxConcurrent);
        }

        public String getEmbedEndpoint() {
            return embedEndpoint;
        }

        public void setEmbedEndpoint(String embedEndpoint) {
            this.embedEndpoint = embedEndpoint == null ? "" : embedEndpoint;
        }

        public String getEmbedApiKey() {
            return embedApiKey;
        }

        public void setEmbedApiKey(String embedApiKey) {
            this.embedApiKey = embedApiKey == null ? "" : embedApiKey;
        }

        public String getEmbedModel() {
            return embedModel;
        }

        public void setEmbedModel(String embedModel) {
            this.embedModel = embedModel == null ? "" : embedModel;
        }

        public String getEmbedCacheDir() {
            return embedCacheDir;
        }

        public void setEmbedCacheDir(String embedCacheDir) {
            this.embedCacheDir = embedCacheDir == null ? "" : embedCacheDir;
        }

        public String getEmbedStore() {
            return embedStore;
        }

        public void setEmbedStore(String embedStore) {
            this.embedStore = embedStore == null || embedStore.isBlank() ? "both" : embedStore.trim();
        }

        public String getPgvectorUrl() {
            return pgvectorUrl;
        }

        public void setPgvectorUrl(String pgvectorUrl) {
            this.pgvectorUrl = pgvectorUrl == null ? "" : pgvectorUrl.trim();
        }

        public String getPgvectorUsername() {
            return pgvectorUsername;
        }

        public void setPgvectorUsername(String pgvectorUsername) {
            this.pgvectorUsername = pgvectorUsername == null ? "" : pgvectorUsername;
        }

        public String getPgvectorPassword() {
            return pgvectorPassword;
        }

        public void setPgvectorPassword(String pgvectorPassword) {
            this.pgvectorPassword = pgvectorPassword == null ? "" : pgvectorPassword;
        }

        public int getPgvectorDimensions() {
            return pgvectorDimensions;
        }

        public void setPgvectorDimensions(int pgvectorDimensions) {
            this.pgvectorDimensions = pgvectorDimensions <= 0 ? 256 : pgvectorDimensions;
        }

        public String getPgvectorIndex() {
            return pgvectorIndex;
        }

        public void setPgvectorIndex(String pgvectorIndex) {
            this.pgvectorIndex = pgvectorIndex == null || pgvectorIndex.isBlank() ? "hnsw" : pgvectorIndex.trim();
        }

        public int getPgvectorIvfflatLists() {
            return pgvectorIvfflatLists;
        }

        public void setPgvectorIvfflatLists(int pgvectorIvfflatLists) {
            this.pgvectorIvfflatLists = pgvectorIvfflatLists <= 0 ? 100 : pgvectorIvfflatLists;
        }

        public int getPgvectorHnswM() {
            return pgvectorHnswM;
        }

        public void setPgvectorHnswM(int pgvectorHnswM) {
            this.pgvectorHnswM = pgvectorHnswM <= 0 ? 16 : pgvectorHnswM;
        }

        public int getPgvectorHnswEfConstruction() {
            return pgvectorHnswEfConstruction;
        }

        public int getFewShotTopK() {
            return fewShotTopK;
        }

        public void setFewShotTopK(int fewShotTopK) {
            this.fewShotTopK = fewShotTopK <= 0 ? 3 : fewShotTopK;
        }

        public void setPgvectorHnswEfConstruction(int pgvectorHnswEfConstruction) {
            this.pgvectorHnswEfConstruction = pgvectorHnswEfConstruction <= 0 ? 64 : pgvectorHnswEfConstruction;
        }
    }

    public static class R2rml {
        private String baseIri = "https://cmdevops.cmcc.com/ontology/soc#";
        private String onConflict = "skip";

        public String getBaseIri() {
            return baseIri;
        }

        public String baseIri() {
            return baseIri == null || baseIri.isBlank()
                    ? "https://cmdevops.cmcc.com/ontology/soc#"
                    : baseIri;
        }

        public void setBaseIri(String baseIri) {
            this.baseIri = baseIri;
        }

        public String getOnConflict() {
            return onConflict;
        }

        public String onConflict() {
            return onConflict == null || onConflict.isBlank() ? "skip" : onConflict;
        }

        public void setOnConflict(String onConflict) {
            this.onConflict = onConflict;
        }
    }

    public static class Catalog {
        private String type = "trino";
        private String route = "TRINO";
        private String url;
        private String username;
        private String password;
        private String driver;

        public String getType() {
            return type;
        }

        public void setType(String type) {
            this.type = type;
        }

        public String getRoute() {
            return route;
        }

        public void setRoute(String route) {
            this.route = route;
        }

        public String getUrl() {
            return url;
        }

        public void setUrl(String url) {
            this.url = url;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }

        public String getDriver() {
            return driver;
        }

        public void setDriver(String driver) {
            this.driver = driver;
        }

        public boolean isDirect() {
            return "DIRECT".equalsIgnoreCase(route);
        }

        public String resolveDriver() {
            if (driver != null && !driver.isBlank()) {
                return driver;
            }
            return switch (type.toLowerCase()) {
                case "mysql", "doris" -> "com.mysql.cj.jdbc.Driver";
                case "postgresql", "postgres" -> "org.postgresql.Driver";
                case "clickhouse" -> "com.clickhouse.jdbc.ClickHouseDriver";
                case "trino" -> "io.trino.jdbc.TrinoDriver";
                default -> null;
            };
        }
    }
}
