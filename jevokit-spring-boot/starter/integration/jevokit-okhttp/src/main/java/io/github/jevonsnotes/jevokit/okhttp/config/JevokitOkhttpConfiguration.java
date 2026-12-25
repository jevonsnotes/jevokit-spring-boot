package io.github.jevonsnotes.jevokit.okhttp.config;

import cn.hutool.core.text.AntPathMatcher;
import cn.hutool.core.util.StrUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import okhttp3.Authenticator;
import okhttp3.*;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.cloud.context.config.annotation.RefreshScope;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.Primary;
import io.github.jevonsnotes.jevokit.okhttp.interceptor.CustomOkhttpConfiguration;
import io.github.jevonsnotes.jevokit.okhttp.util.OkHttpUtil;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.IOException;
import java.net.*;
import java.security.KeyManagementException;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

 /**
 * okhttp 自动装配：构建直连/代理双客户端 + 连接池 + OkHttpUtil 门面 Bean。
 *
 * <p>用法：按 jevokit.ok.http.* 配置装配；个性化定制注册 CustomOkhttpConfiguration Bean
 * （缺省提供空实现占位， @ConditionalOnMissingBean 兜底）。
 *
 * <p>关键约束与取舍：
 * <ul>
 *   <li>两客户端共享同一 createBasicBuilder 基座（超时/连接池/SSL/禁重试），代理客户端额外挂
 *       ProxySelector——always 模式由此实现"代理不可用自动切换下一个"（connectFailed 时从缓存剔除）；</li>
 *   <li>代理缓存以 static 不可变快照共享：CheckLevel=all 用 volatile 引用整体替换的全局快照
 *       （proxySnapshot），CheckLevel=uri 用 ConcurrentHashMap 按 uri 存放不可变列表
 *       （uriProxySnapshots）；连接失败剔除 = 复制新列表剔除后整体替换引用（不原地修改），
 *       快照排空后下次 select 自动按配置整体重建（不累加），多实例部署时各进程独立；
 *       重建逐条解析防御（坏条目跳过不拖垮整表），全坏配置 fail-closed 拒绝静默回落直连；</li>
 *   <li>代理认证器带 407 护栏：仅对确信来自代理本身的 407 回发 Basic 凭据（非代理路由/HTTPS
 *       隧道内/已带凭据仍 407 均不回），防不可信源站伪装 407 骗取代理凭据；</li>
 *   <li>信任所有证书（X509TrustManager 空实现 + hostnameVerifier 恒真）：为兼容自签内网代理的
 *       有意取舍，等于放弃服务端身份校验，仅宜在受控网络使用。</li>
 * </ul>
 */
@Slf4j
@RequiredArgsConstructor
@Configuration
//@EnableConfigurationProperties(OkhttpProperties.class)
public class JevokitOkhttpConfiguration {
    /** 全局代理不可变快照（CheckLevel=all 时用），volatile 引用整体替换，列表本身不可变 */
    private static volatile List<Proxy> proxySnapshot = Collections.emptyList();

    /** URI 级代理不可变快照（CheckLevel=uri 时用），值为不可变列表，剔除/重建均整表替换 */
    private static final Map<URI, List<Proxy>> uriProxySnapshots = new ConcurrentHashMap<>();
    @Lazy
    @Autowired
    private OkhttpProperties properties;

    @Bean
    /**
    * 门面 Bean：直连 + 代理双客户端一次装配。
    * @param properties 行为配置
    * @param customOkhttpConfiguration 使用方个性化定制（缺省空实现占位）
    * @param pool 共享连接池
    * @return OkHttpUtil 门面单例
    */
    public OkHttpUtil okhttpUtil(OkhttpProperties properties, CustomOkhttpConfiguration customOkhttpConfiguration,ConnectionPool pool){
        return  new OkHttpUtil(properties,okHttpClient(customOkhttpConfiguration,pool),okHttpProxyClient(customOkhttpConfiguration,pool));
    }
    @RefreshScope
    @Bean
    /**
    * 配置 Bean（@RefreshScope 支持热更新）。
    * @return jevokit.ok.http.* 绑定实例
    */
    public OkhttpProperties okhttpProperties(){
        return new OkhttpProperties();
    }

    @ConditionalOnMissingBean
    @Bean
    /**
    * 个性化定制缺省占位：空实现，@ConditionalOnMissingBean 兜底——使用方注册自己的
    * CustomOkhttpConfiguration Bean 即覆盖。
    * @return 空实现实例
    */
    public CustomOkhttpConfiguration customOkhttpInterceptor(){
        return new CustomOkhttpConfiguration() {
            /**
            * 匿名覆写：直连客户端空定制（缺省占位）。
            */
            @Override
            public void configClient(OkHttpClient.Builder builder) {

            }

            /**
            * 匿名覆写：代理客户端空定制（缺省占位）。
            */
            @Override
            public void configProxyClient(OkHttpClient.Builder builder) {

            }
        };
    }
    @Primary
    @Bean
    /**
    * 直连客户端 Bean（@Primary）：基础 Builder + 个性化定制，不带代理。
    * @param customOkhttpConfiguration 个性化定制回调
    * @param pool 共享连接池
    * @return 直连 OkHttpClient
    */
    public OkHttpClient okHttpClient(CustomOkhttpConfiguration customOkhttpConfiguration,ConnectionPool pool) {

        // 获取基础配置
        OkHttpClient.Builder builder = createBasicBuilder(pool);
        //个性化配置，通过实现CustomOkhttpConfiguration类并注入bean来实现
        customOkhttpConfiguration.configClient(builder);

        return builder.build();
    }
    @Bean(name = "OKHTTP_PROXY_CLIENT")
    /**
    * 代理客户端 Bean：基础 Builder + initProxy（ProxySelector 多代理切换 + 可选代理认证）
    * + 个性化定制。
    * @param customOkhttpConfiguration 个性化定制回调（作用于代理客户端）
    * @param pool 共享连接池
    * @return 代理 OkHttpClient（Bean 名 OKHTTP_PROXY_CLIENT）
    */
    public OkHttpClient okHttpProxyClient(CustomOkhttpConfiguration customOkhttpConfiguration,ConnectionPool pool) {
        // 获取基础配置
        OkHttpClient.Builder builder = createBasicBuilder(pool);
        // 增加代理配置
        initProxy(builder);
        //个性化配置，通过实现CustomOkhttpConfiguration类并注入bean来实现
        customOkhttpConfiguration.configProxyClient(builder);
        return builder.build();
    }

    /**
     * 创建一个通用builder
     * @return
     */
    public OkHttpClient.Builder createBasicBuilder(ConnectionPool pool){
        return new OkHttpClient.Builder()
                .sslSocketFactory(sslSocketFactory(), x509TrustManager())
                // 是否开启缓存
                .retryOnConnectionFailure(false)
                .connectionPool(pool)
                .connectTimeout(properties.getConnectTimeout(), TimeUnit.SECONDS)
                .readTimeout(properties.getReadTimeout(), TimeUnit.SECONDS)
                .writeTimeout(properties.getWriteTimeout(), TimeUnit.SECONDS)
                .hostnameVerifier((hostname, session) -> true);
    }

    /**
     * 初始化代理配置
     * @param builder
     */
    public void initProxy(OkHttpClient.Builder builder ){
        builder
                .hostnameVerifier((hostname, session) -> true)
                .eventListener(new EventListener() {
                    /**
                    * EventListener 覆写：代理连接失败时按 CheckLevel 从快照剔除该代理（uri 级或全局）。
                    * 不可变快照不原地修改：复制新列表剔除后整体替换引用（all 级替换 volatile 字段，
                    * uri 级 put 回 ConcurrentHashMap），并发读写安全。
                    */
                    @Override
                    public void connectFailed(@NotNull Call call, @NotNull InetSocketAddress inetSocketAddress, @NotNull Proxy proxy, @Nullable Protocol protocol, @NotNull IOException ioe) {
                        URI target = call.request().url().uri();
                        if(properties.getProxyCheckLevel().equals(OkhttpProperties.CheckLevel.all)){
                            log.error("connect failed [{}], remove the proxy [{}] from the proxy-cache, target [{}]", ioe, proxy, target, ioe);
                            List<Proxy> current = proxySnapshot;
                            List<Proxy> updated = new ArrayList<>(current);
                            updated.remove(proxy);
                            proxySnapshot = Collections.unmodifiableList(updated);
                        } else {
                            List<Proxy> current = uriProxySnapshots.get(target);
                            if(current != null && !current.isEmpty()){
                                log.error("connect failed [{}], remove the proxy [{}] from the proxy-cache for uri [{}]", ioe, proxy, target, ioe);
                                List<Proxy> updated = new ArrayList<>(current);
                                updated.remove(proxy);
                                uriProxySnapshots.put(target, Collections.unmodifiableList(updated));
                            }
                        }
                    }
                })
                // 设置代理
                .proxySelector(new ProxySelector() {
                    /**
                    * ProxySelector 覆写：忽略名单直连（不可变单元素列表）；快照命中直接返回；
                    * 快照为空则按配置整体重建。
                    */
                    @Override
                    public List<Proxy> select(URI uri) {
                        if(isProxyIgnored(uri.getHost())){
                            return Collections.singletonList(Proxy.NO_PROXY);
                        }
                        boolean checkAll = OkhttpProperties.CheckLevel.all.equals(properties.getProxyCheckLevel());
                        List<Proxy> cached = checkAll ? proxySnapshot : uriProxySnapshots.get(uri);
                        if(cached != null && !cached.isEmpty()){
                            return cached;
                        }
                        // 缓存为空，按配置重建（整体替换不累加；全坏配置 fail-closed 拒绝直连）
                        return refreshFromConfig(uri, checkAll);
                    }

                    /**
                    * ProxySelector 覆写：失败仅记日志（剔除逻辑在 EventListener 侧）。
                    */
                    @Override
                    public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
                        log.error("connect failed, url [{}], socket [{}], cause [{}]", uri, sa, ioe, ioe);
                    }
                })
        ;
        //设置代理服务器账号密码（带 407 护栏，仅对确信来自代理本身的 407 回发凭据，见 proxyAuthenticator）
        if(StrUtil.isNotBlank(properties.getProxyUsername())){
            builder.proxyAuthenticator(proxyAuthenticator());
        }
    }

    /**
    * 构建带护栏的代理认证器：仅对"确信来自代理本身"的 407 回发 Basic 凭据。
    * OkHttp 不区分 407 来自代理还是源站，无护栏时不可信源站/直连目标可伪装 407 骗取代理凭据。
    * 护栏依次：非代理路由（route 为 null 或代理类型非 HTTP，407 是源站发的）不回；
    * TLS 握手已完成的 407（HTTPS 隧道内、来自源站）不回；HTTPS 请求非 CONNECT 建隧道阶段不回；
    * 已带 Proxy-Authorization 仍 407（凭据无效，防重试风暴）不回。密码 null 兜底空串。
    * @return 认证器（护栏命中返回 null 即放弃重试；其余回发带凭据的新请求）
    */
    private Authenticator proxyAuthenticator() {
        return (route, response) -> {
            if(route == null || route.proxy() == null || route.proxy().type() != Proxy.Type.HTTP){
                // 直连路由（NO_PROXY）的 407 由源站发出，不能回代理凭据
                return null;
            }
            if(response.handshake() != null){
                // TLS 已建立：407 来自隧道内源站而非代理
                return null;
            }
            Request request = response.request();
            if(request.url().isHttps() && !"CONNECT".equals(request.method())){
                // HTTPS 非建隧道阶段：407 不应来自代理
                return null;
            }
            if(request.header("Proxy-Authorization") != null){
                // 已带凭据仍 407：回发同一凭据只会造成重试风暴
                return null;
            }
            String credential = Credentials.basic(properties.getProxyUsername(), StrUtil.nullToEmpty(properties.getProxyPassword()));
            return request.newBuilder()
                    .header("Proxy-Authorization", credential)
                    .build();
        };
    }
    @Bean
    /**
    * 信任所有证书的 TrustManager（兼容自签内网代理的有意取舍，见类注释）。
    * @return 空校验实现
    */
    public X509TrustManager x509TrustManager() {
        return new X509TrustManager() {
            /**
            * TrustManager 覆写：空实现（信任所有，见类注释取舍）。
            */
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType){
            }
            /**
            * TrustManager 覆写：空实现（信任所有）。
            */
            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType){
            }
            /**
            * TrustManager 覆写：返回空数组（不限制签发者）。
            */
            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
    }
    @Bean
    /**
    * 随信任策略构建的 SSLSocketFactory；构建失败记日志并返回 null（OkHttp 回落默认工厂）。
    * @return TLS SSLSocketFactory，失败时 null
    */
    public SSLSocketFactory sslSocketFactory() {
        try {
            // 信任任何链接
            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(null, new TrustManager[]{x509TrustManager()}, new SecureRandom());
            return sslContext.getSocketFactory();
        } catch (NoSuchAlgorithmException | KeyManagementException e) {
            log.error(e.getMessage(),e);
        }
        return null;
    }
    @Bean
    /**
    * 两客户端共享的连接池：容量与保活时长取自配置（maxIdleConnections/keepAliveDuration）。
    * @param properties 连接池参数来源
    * @return 共享连接池
    */
    public ConnectionPool pool(OkhttpProperties properties) {
        return new ConnectionPool(properties.getMaxIdleConnections(), properties.getKeepAliveDuration(), TimeUnit.SECONDS);
    }



    /**
    * Ant 风格匹配代理绕过名单。
    */
    private boolean isProxyIgnored(String host) {
        boolean isIgnore = false;
        AntPathMatcher antPathMatcher = new AntPathMatcher();
        // 代理绕过
        for (String ignoreHost : this.properties.getProxyIgnores()) {
            if (antPathMatcher.match(ignoreHost, host)) {
                isIgnore = true;
                log.debug("ignore used proxy host[{}][{}][{}]", host, ignoreHost, isIgnore);
                break;
            }
        }
        return isIgnore;
    }
    /**
    * 从配置重建代理快照（不可变列表）并整体替换缓存引用。
    * 调用方：ProxySelector.select()（快照为空时）——整体替换而非累加，重复重建不堆积重复代理。
    * 逐条解析防御：单条坏配置（端口非数字/越界/形态不符）跳过并 warn（只记原因类别，不打印配置
    * 原值，防代理地址等敏感信息进日志），不拖垮整表；fail-closed：配置了代理但全部条目无效时抛
    * IllegalStateException 拒绝静默回落直连（OkHttp 对空代理表回落 NO_PROXY 直连）。
    * @param uri 目标 uri（uri 级快照键；all 级忽略）
    * @param checkAll true=替换全局 volatile 快照；false=写回 uri 级 ConcurrentHashMap
    * @return 重建后的不可变代理列表
    */
    private List<Proxy> refreshFromConfig(URI uri, boolean checkAll) {
        List<Proxy> proxies = new ArrayList<>();
        for(String raw : properties.getProxyHosts()){
            String entry = StrUtil.trimToNull(raw);
            if(entry == null){
                continue;
            }
            try {
                proxies.add(parseProxy(entry));
            } catch (RuntimeException e) {
                log.warn("skip invalid proxy entry, reason [{}]", e.getClass().getSimpleName());
            }
        }
        if(!properties.getProxyHosts().isEmpty() && proxies.isEmpty()){
            log.error("all [{}] proxy entries are invalid, refuse to fall back to direct connection", properties.getProxyHosts().size());
            throw new IllegalStateException("proxy hosts configured but all entries invalid, refuse direct connection fallback");
        }

        List<Proxy> snapshot = Collections.unmodifiableList(proxies);

        if (checkAll) {
            proxySnapshot = snapshot;
        } else {
            uriProxySnapshots.put(uri, snapshot);
        }
        return snapshot;
    }

    /**
    * 解析单条代理地址为 HTTP 代理，支持 IPv4 形态（host:port）与 IPv6 字面量形态（[::1]:8080，
    * 该形态按 ']' 切分而非 split(":")——IPv6 冒号会被 split 静默切碎丢弃）。
    * 端口非数字抛 NumberFormatException，形态不符/端口越界抛 IllegalArgumentException，由调用方跳过。
    */
    private static Proxy parseProxy(String entry) {
        String host;
        String port;
        if(entry.startsWith("[")){
            // IPv6 字面量：按 ']' 定界 host 与 port
            int close = entry.indexOf(']');
            if(close < 0 || close + 2 > entry.length() || entry.charAt(close + 1) != ':'){
                throw new IllegalArgumentException("malformed ipv6 literal");
            }
            host = entry.substring(0, close + 1);
            port = entry.substring(close + 2);
        } else {
            // IPv4 / 域名形态：按首个 ':' 定界
            int colon = entry.indexOf(':');
            if(colon <= 0 || colon == entry.length() - 1){
                throw new IllegalArgumentException("malformed host:port");
            }
            host = entry.substring(0, colon);
            port = entry.substring(colon + 1);
        }
        int portNumber = Integer.parseInt(port);
        if(portNumber <= 0 || portNumber > 65535){
            throw new IllegalArgumentException("port out of range");
        }
        return new Proxy(Proxy.Type.HTTP, new InetSocketAddress(host, portNumber));
    }
}
