package io.github.jevonsnotes.jevokit.okhttp.config;

import io.github.jevonsnotes.jevokit.core.exception.OkHttpStatusRuntimeException;
import io.github.jevonsnotes.jevokit.okhttp.interceptor.CustomOkhttpConfiguration;
import io.github.jevonsnotes.jevokit.okhttp.util.OkHttpUtil;
import okhttp3.Address;
import okhttp3.Authenticator;
import okhttp3.CertificatePinner;
import okhttp3.ConnectionSpec;
import okhttp3.Dns;
import okhttp3.Handshake;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.Route;
import okhttp3.CipherSuite;
import okhttp3.TlsVersion;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.net.SocketFactory;
import javax.net.ssl.HostnameVerifier;
import java.io.IOException;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.security.cert.Certificate;
import java.util.Collections;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 代理认证器 407 护栏回归（安全增量 R1/R8）。
 *
 * <p>OkHttp 不区分 407 来自代理还是源站，无护栏的 proxyAuthenticator 对任意 407 都回发
 * Basic 凭据——不可信源站/直连目标可伪装 407 骗取代理凭据。护栏四道：非代理路由（route 为
 * null 或代理类型非 HTTP）、TLS 握手已完成（HTTPS 隧道内来自源站）、HTTPS 非 CONNECT 阶段、
 * 请求已带 Proxy-Authorization 仍 407（防重试风暴）；仅"确信来自代理本身"的 407 才回凭据。
 *
 * <p>验证双路：MockWebServer 扮演假代理做端到端（重复 407 第二轮必须放弃，不再回发）；
 * 其余护栏直接构造 route/response 调用认证器 lambda 断言返回 null/非 null（不必起真实服务器）。
 * 另含 R8：OkhttpProperties 的代理凭据经 @ToString.Exclude 不进 toString。
 */
class JevokitOkhttpProxyAuthenticatorGuardTest {

    private MockWebServer server;

    @BeforeEach
    void setUp() throws IOException {
        server = new MockWebServer();
        server.start();
    }

    @AfterEach
    void tearDown() throws IOException {
        server.shutdown();
    }

    // ------------------------------------------------------------------
    // 端到端：重复 407 第二轮放弃（防凭据重发/重试风暴）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("重复 407：第一轮回发凭据，第二轮护栏命中返回 null 放弃，无第三轮重试")
    void repeat407SecondRoundGivesUpWithoutRetryStorm() throws Exception {
        OkhttpProperties props = credentialedProps("127.0.0.1:" + server.getPort());
        OkHttpClient client = proxyClient(props);
        OkHttpUtil util = new OkHttpUtil(props, null, client);
        server.enqueue(new MockResponse().setResponseCode(407));
        server.enqueue(new MockResponse().setResponseCode(407));

        assertThatThrownBy(() -> util.get("http://target.example/via-proxy"))
                .as("护栏放弃后 407 原样上抛（throwout 默认模式）")
                .isInstanceOf(OkHttpStatusRuntimeException.class)
                .hasFieldOrPropertyWithValue("code", 407);

        assertThat(server.getRequestCount())
                .as("恰好两轮：首轮无凭据、次轮带凭据，第三轮不存在（否则即重试风暴）")
                .isEqualTo(2);
        RecordedRequest first = server.takeRequest(3, TimeUnit.SECONDS);
        RecordedRequest second = server.takeRequest(3, TimeUnit.SECONDS);
        assertThat(first).as("首轮请求应已到达").isNotNull();
        assertThat(second).as("次轮请求应已到达").isNotNull();
        assertThat(first.getHeader("Proxy-Authorization"))
                .as("首轮 407 尚未带凭据，认证器应回发")
                .isNull();
        assertThat(second.getHeader("Proxy-Authorization"))
                .as("次轮携带回发的 Basic 凭据")
                .startsWith("Basic ");
    }

    // ------------------------------------------------------------------
    // lambda 级：各护栏命中返回 null / 代理本体的 407 正常回凭据
    // ------------------------------------------------------------------

    @Test
    @DisplayName("非代理路由的 407 不回凭据（route 为 null 或 NO_PROXY 直连路由）")
    void nonProxyRoute407DoesNotLeakCredentials() throws Exception {
        Authenticator authenticator = authenticatorOf(credentialedProps("127.0.0.1:8088"));
        Request plainGet = new Request.Builder().url("http://target.example/a").build();
        Response response407 = response407(plainGet, null);

        assertThat(authenticator.authenticate(null, response407))
                .as("route 为 null（无法确认来自代理）不回凭据")
                .isNull();
        assertThat(authenticator.authenticate(directRoute(), response407))
                .as("直连路由（NO_PROXY）的 407 是源站发的，不回代理凭据")
                .isNull();
    }

    @Test
    @DisplayName("TLS 握手已完成的 407（HTTPS 隧道内、来自源站）不回凭据")
    void tunneled407DoesNotLeakCredentials() throws Exception {
        Authenticator authenticator = authenticatorOf(credentialedProps("127.0.0.1:8088"));
        Request plainGet = new Request.Builder().url("http://target.example/a").build();
        Handshake handshake = Handshake.get(TlsVersion.TLS_1_2,
                CipherSuite.forJavaName("TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256"),
                Collections.<Certificate>emptyList(), Collections.<Certificate>emptyList());

        assertThat(authenticator.authenticate(proxyRoute(), response407(plainGet, handshake)))
                .as("handshake 非空说明 407 穿过了 HTTPS 隧道、由源站发出，不回代理凭据")
                .isNull();
    }

    @Test
    @DisplayName("HTTPS 请求非 CONNECT 建隧道阶段的 407 不回凭据")
    void httpsNonConnect407DoesNotLeakCredentials() throws Exception {
        Authenticator authenticator = authenticatorOf(credentialedProps("127.0.0.1:8088"));
        Request httpsGet = new Request.Builder().url("https://target.example/a").build();

        assertThat(authenticator.authenticate(proxyRoute(), response407(httpsGet, null)))
                .as("HTTPS 阶段（非 CONNECT）的 407 不应来自代理，不回凭据")
                .isNull();
    }

    @Test
    @DisplayName("代理本体 407 正常回凭据：明文 http 与 CONNECT 建隧道两形态")
    void proxySourced407ReturnsCredentials() throws Exception {
        Authenticator authenticator = authenticatorOf(credentialedProps("127.0.0.1:8088"));

        Request plainGet = new Request.Builder().url("http://target.example/a").build();
        Request viaPlainHttp = authenticator.authenticate(proxyRoute(), response407(plainGet, null));
        assertThat(viaPlainHttp).as("明文 http 经 HTTP 代理的 407 应回凭据").isNotNull();
        assertThat(viaPlainHttp.header("Proxy-Authorization")).startsWith("Basic ");

        Request connect = new Request.Builder().url("https://target.example/a").method("CONNECT", null).build();
        Request viaConnect = authenticator.authenticate(proxyRoute(), response407(connect, null));
        assertThat(viaConnect).as("HTTPS 建隧道（CONNECT）阶段的 407 是代理发的，应回凭据").isNotNull();
        assertThat(viaConnect.header("Proxy-Authorization")).startsWith("Basic ");
    }

    // ------------------------------------------------------------------
    // R8：代理凭据不进 toString
    // ------------------------------------------------------------------

    @Test
    @DisplayName("OkhttpProperties.toString 不含代理用户名/密码（@ToString.Exclude）")
    void credentialsExcludedFromToString() {
        OkhttpProperties props = new OkhttpProperties();
        props.setProxyUsername("secret-proxy-user");
        props.setProxyPassword("secret-proxy-pass");

        String text = props.toString();
        assertThat(text)
                .as("@Data 生成的 toString 不得携带明文凭据")
                .doesNotContain("secret-proxy-user")
                .doesNotContain("secret-proxy-pass");
        assertThat(text).as("sanity：toString 本身正常生成（其余字段仍在）").contains("proxyHosts");
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static OkhttpProperties credentialedProps(String proxyHost) {
        OkhttpProperties props = new OkhttpProperties();
        props.setProxyMode(OkhttpProperties.ProxyMode.always);
        props.setProxyCheckLevel(OkhttpProperties.CheckLevel.all);
        props.setProxyHosts(Collections.singletonList(proxyHost));
        props.setProxyUsername("proxy-user");
        props.setProxyPassword("proxy-pass");
        props.setConnectTimeout(3);
        props.setReadTimeout(3);
        return props;
    }

    /** 从装配出的代理客户端取认证器（props 配置了 proxyUsername 才会挂载） */
    private static Authenticator authenticatorOf(OkhttpProperties props) throws Exception {
        Authenticator authenticator = proxyClient(props).proxyAuthenticator();
        assertThat(authenticator).as("配置了代理用户名应挂载认证器").isNotNull();
        return authenticator;
    }

    private static OkHttpClient proxyClient(OkhttpProperties props) throws Exception {
        JevokitOkhttpConfiguration configuration = new JevokitOkhttpConfiguration();
        Field propertiesField = JevokitOkhttpConfiguration.class.getDeclaredField("properties");
        propertiesField.setAccessible(true);
        propertiesField.set(configuration, props);
        CustomOkhttpConfiguration noOpCustom = new CustomOkhttpConfiguration() {
            @Override
            public void configClient(OkHttpClient.Builder builder) {
            }

            @Override
            public void configProxyClient(OkHttpClient.Builder builder) {
            }
        };
        return configuration.okHttpProxyClient(noOpCustom, configuration.pool(props));
    }

    /** 构造 407 响应（handshake 传 null 表示 TLS 未建立） */
    private static Response response407(Request request, Handshake handshake) {
        Response.Builder builder = new Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(407)
                .message("Proxy Authentication Required");
        if (handshake != null) {
            builder.handshake(handshake);
        }
        return builder.build();
    }

    /** 经 HTTP 代理的路由（代理本体 407 的合法形态） */
    private static Route proxyRoute() {
        return routeOf(new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", 8088)));
    }

    /** 直连路由（NO_PROXY，407 只可能来自源站） */
    private static Route directRoute() {
        return routeOf(Proxy.NO_PROXY);
    }

    private static Route routeOf(Proxy proxy) {
        HostnameVerifier acceptAll = (hostname, session) -> true;
        Address address = new Address("target.example", 80, Dns.SYSTEM, SocketFactory.getDefault(),
                null, acceptAll, CertificatePinner.DEFAULT, Authenticator.NONE, null,
                Collections.singletonList(Protocol.HTTP_1_1),
                Collections.singletonList(ConnectionSpec.MODERN_TLS),
                ProxySelector.getDefault());
        return new Route(address, proxy, new InetSocketAddress("target.example", 80));
    }
}
