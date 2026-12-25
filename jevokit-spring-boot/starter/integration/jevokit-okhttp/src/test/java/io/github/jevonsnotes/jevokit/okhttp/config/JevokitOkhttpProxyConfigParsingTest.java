package io.github.jevonsnotes.jevokit.okhttp.config;

import io.github.jevonsnotes.jevokit.okhttp.interceptor.CustomOkhttpConfiguration;
import okhttp3.OkHttpClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.net.Inet6Address;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 代理地址解析防御回归（安全增量 R2/R3）。
 *
 * <p>R2 逐条解析防御：refreshFromConfig 位于 select 热路径，旧实现 split+parseInt 遇单条坏配置
 * （端口非数字/越界/形态不符）即抛异常、整表失败；现逐条 try/catch 跳过坏条目（warn 只记原因
 * 类别、不打印配置原值，防敏感信息进日志），好条目照常生效。
 *
 * <p>R3 ①IPv6 字面量支持：[::1]:8080 形态按 ']' 定界解析（split(":") 会把 IPv6 冒号切碎静默丢弃）；
 * ②fail-closed：配置了 proxyHosts 但全部条目无效时 select 抛 IllegalStateException 拒绝静默回落
 * 直连（OkHttp 对空代理表回落 NO_PROXY）——宁可失败不可绕行；proxyHosts 本身为空时维持旧语义
 * （空表直连），不收紧。
 */
class JevokitOkhttpProxyConfigParsingTest {

    /** 静态快照为进程级共享：每个用例前后复位，避免用例间串扰 */
    @BeforeEach
    @AfterEach
    void resetStaticSnapshots() throws Exception {
        Field snapshotField = JevokitOkhttpConfiguration.class.getDeclaredField("proxySnapshot");
        snapshotField.setAccessible(true);
        snapshotField.set(null, Collections.emptyList());
        Field uriField = JevokitOkhttpConfiguration.class.getDeclaredField("uriProxySnapshots");
        uriField.setAccessible(true);
        ((Map<?, ?>) uriField.get(null)).clear();
    }

    // ------------------------------------------------------------------
    // R2：坏条目跳过不拖垮整表
    // ------------------------------------------------------------------

    @Test
    @DisplayName("混合配置：坏端口/缺端口/越界/纯空白条目跳过不抛，好条目照常生效")
    void invalidEntriesSkippedValidOnesSurvive() throws Exception {
        OkhttpProperties props = props(OkhttpProperties.CheckLevel.all,
                "127.0.0.1:not-a-port", // 端口非数字
                "no-port-host",         // 缺端口
                ":8088",                // 缺 host
                "127.0.0.1:",           // 空端口
                "host:8088:x",          // 多余片段（端口段非数字）
                "127.0.0.1:0",          // 端口越界（下界）
                "127.0.0.1:70000",      // 端口越界（上界）
                "   ",                  // 纯空白
                "",                     // 空串
                "127.0.0.1:8088");      // 唯一好条目
        OkHttpClient client = proxyClient(props);

        List<Proxy> selected = client.proxySelector().select(URI.create("http://svc.example.com/a"));

        assertThat(selected).as("十条配置仅一条合法，应只解析出该条且不抛异常").hasSize(1);
        InetSocketAddress address = (InetSocketAddress) selected.get(0).address();
        assertThat(address.getHostString()).isEqualTo("127.0.0.1");
        assertThat(address.getPort()).isEqualTo(8088);
    }

    // ------------------------------------------------------------------
    // R3①：IPv6 字面量
    // ------------------------------------------------------------------

    @Test
    @DisplayName("IPv6 字面量条目可解析：[::1]:8088 与 IPv4 条目并存")
    void ipv6LiteralEntryIsParsed() throws Exception {
        OkhttpProperties props = props(OkhttpProperties.CheckLevel.all, "[::1]:8088", "127.0.0.1:8089");
        OkHttpClient client = proxyClient(props);

        List<Proxy> selected = client.proxySelector().select(URI.create("http://svc.example.com/a"));

        assertThat(selected).as("IPv6 字面量不再被 split(\":\") 静默丢弃").hasSize(2);
        InetSocketAddress v6 = (InetSocketAddress) selected.get(0).address();
        assertThat(v6.getPort()).isEqualTo(8088);
        assertThat(v6.getAddress())
                .as("字面量应解析出 IPv6 地址（JDK 17 对 IP 字面量不保留 hostname，按地址类型断言）")
                .isInstanceOf(Inet6Address.class);
        assertThat(v6.getAddress().isLoopbackAddress()).as("::1 为回环地址").isTrue();
        assertThat(((InetSocketAddress) selected.get(1).address()).getPort()).isEqualTo(8089);
    }

    // ------------------------------------------------------------------
    // R3②：fail-closed，拒绝静默回落直连
    // ------------------------------------------------------------------

    @Test
    @DisplayName("全坏配置 fail-closed：select 抛 IllegalStateException 拒绝直连，不残留半成品快照")
    void allInvalidConfigFailsClosedInsteadOfDirectFallback() throws Exception {
        OkHttpClient client = proxyClient(props(OkhttpProperties.CheckLevel.all,
                "127.0.0.1:not-a-port", "[broken-no-close-bracket"));

        assertThatThrownBy(() -> client.proxySelector().select(URI.create("http://svc.example.com/a")))
                .as("配置了代理但全部条目无效：宁可请求失败也不静默直连")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("refuse direct connection");
        assertThat(globalSnapshot()).as("失败路径不得写入任何快照（否则后续 select 命中空表直连）").isEmpty();
    }

    @Test
    @DisplayName("纯空白条目同属全坏：同样 fail-closed，不回落直连")
    void blankOnlyHostsAlsoFailClosed() throws Exception {
        OkHttpClient client = proxyClient(props(OkhttpProperties.CheckLevel.all, "  ", ""));

        assertThatCode(() -> client.proxySelector().select(URI.create("http://svc.example.com/a")))
                .as("配置非空（哪怕全空白）但解析结果为空，必须拒绝直连")
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("proxyHosts 本身为空：维持旧语义空表直连（fail-closed 不收紧未配置代理的场景）")
    void emptyHostsKeepsLegacyDirectFallback() throws Exception {
        OkHttpClient client = proxyClient(props(OkhttpProperties.CheckLevel.all));

        List<Proxy> selected = client.proxySelector().select(URI.create("http://svc.example.com/a"));

        assertThat(selected).as("未配置代理地址时维持旧行为：空表（OkHttp 回落 NO_PROXY），不抛异常").isEmpty();
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static OkhttpProperties props(OkhttpProperties.CheckLevel level, String... hosts) {
        OkhttpProperties props = new OkhttpProperties();
        props.setProxyMode(OkhttpProperties.ProxyMode.always);
        props.setProxyCheckLevel(level);
        props.setProxyHosts(new ArrayList<>(Arrays.asList(hosts)));
        props.setConnectTimeout(3);
        props.setReadTimeout(3);
        return props;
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

    @SuppressWarnings("unchecked")
    private static List<Proxy> globalSnapshot() throws Exception {
        Field field = JevokitOkhttpConfiguration.class.getDeclaredField("proxySnapshot");
        field.setAccessible(true);
        return (List<Proxy>) field.get(null);
    }
}
