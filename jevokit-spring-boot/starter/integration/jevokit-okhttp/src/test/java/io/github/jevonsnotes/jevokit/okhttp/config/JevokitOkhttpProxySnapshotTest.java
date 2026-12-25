package io.github.jevonsnotes.jevokit.okhttp.config;

import io.github.jevonsnotes.jevokit.okhttp.interceptor.CustomOkhttpConfiguration;
import okhttp3.Call;
import okhttp3.EventListener;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 代理快照安全改造回归（公开可变静态缓存 → 不可变快照）。
 *
 * <p>覆盖三类防线：
 * <ol>
 *   <li><b>对外不可变</b>：select 返回的列表（忽略名单直连单元素列表 / 快照列表）一律不可修改，
 *       改动抛 {@link UnsupportedOperationException}，杜绝调用方篡改进程级代理表；</li>
 *   <li><b>重建整体替换</b>：快照耗尽后按配置重建是"整表替换"而非"addAll 累加"，
 *       重复重建不会堆积重复代理（旧实现的并发重建累加 bug 防线）；</li>
 *   <li><b>剔除→再重建循环</b>：all 级与 uri 级两条路径均验证"连接失败剔除 → 快照排空 →
 *       select 自动按配置重建"的完整循环，uri 级同时验证 uri 间隔离。</li>
 * </ol>
 * 旧公开静态字段（PROXY_CACHE / PROXY_CACHE_URI）已移除，用例一并锚定其不可再被外部访问。
 */
class JevokitOkhttpProxySnapshotTest {

    private static final String PROXY_1 = "127.0.0.1:8088";
    private static final String PROXY_2 = "127.0.0.1:8089";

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
    // ① select 返回列表不可变
    // ------------------------------------------------------------------

    @Test
    @DisplayName("select 返回的代理快照不可变：add/remove 均抛 UnsupportedOperationException")
    void selectReturnsUnmodifiableSnapshot() throws Exception {
        OkhttpProperties props = props(OkhttpProperties.CheckLevel.all, PROXY_1, PROXY_2);
        OkHttpClient client = proxyClient(props);

        List<Proxy> selected = client.proxySelector().select(URI.create("http://svc.example.com/a"));

        assertThat(selected).hasSize(2);
        assertThatThrownBy(() -> selected.add(Proxy.NO_PROXY))
                .as("快照列表禁止新增")
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> selected.remove(0))
                .as("快照列表禁止删除")
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> selected.set(0, Proxy.NO_PROXY))
                .as("快照列表禁止替换元素")
                .isInstanceOf(UnsupportedOperationException.class);
        // 返回的就是内部快照本身（不额外拷贝可变视图）
        assertThat(globalSnapshot()).isSameAs(selected);
    }

    @Test
    @DisplayName("忽略名单直连返回的 NO_PROXY 列表不可变")
    void ignoredHostReturnsUnmodifiableNoProxyList() throws Exception {
        OkhttpProperties props = props(OkhttpProperties.CheckLevel.all, PROXY_1);
        props.setProxyIgnores(Arrays.asList("ignore.example.com"));
        OkHttpClient client = proxyClient(props);

        List<Proxy> selected = client.proxySelector().select(URI.create("http://ignore.example.com/a"));

        assertThat(selected).containsExactly(Proxy.NO_PROXY);
        assertThatThrownBy(() -> selected.add(Proxy.NO_PROXY))
                .as("直连名单列表同样不可修改")
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("uri 级快照不可变（ConcurrentHashMap 中存放的也是不可变列表）")
    void uriLevelSnapshotIsUnmodifiable() throws Exception {
        OkhttpProperties props = props(OkhttpProperties.CheckLevel.uri, PROXY_1, PROXY_2);
        OkHttpClient client = proxyClient(props);
        URI uri = URI.create("http://svc-a.example.com/a");

        List<Proxy> selected = client.proxySelector().select(uri);

        assertThat(selected).hasSize(2);
        assertThatThrownBy(() -> selected.remove(0))
                .as("uri 级快照列表禁止删除")
                .isInstanceOf(UnsupportedOperationException.class);
        assertThat(uriSnapshots().get(uri)).isSameAs(selected);
    }

    @Test
    @DisplayName("旧公开可篡改静态字段 PROXY_CACHE / PROXY_CACHE_URI 已移除")
    void legacyPublicMutableCachesAreGone() {
        assertThat(JevokitOkhttpConfiguration.class.getFields())
                .extracting(Field::getName)
                .as("代理缓存不得再以 public static 可变字段暴露")
                .doesNotContain("PROXY_CACHE", "PROXY_CACHE_URI");
    }

    // ------------------------------------------------------------------
    // ② 缓存耗尽后重建：整体替换而非累加（旧 addAll bug 防线）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("快照耗尽后重建：整体替换为配置项（不累加），重复重建不堆积重复代理")
    void exhaustedSnapshotRebuildReplacesInsteadOfAccumulating() throws Exception {
        OkhttpProperties props = props(OkhttpProperties.CheckLevel.all, PROXY_1, PROXY_2);
        OkHttpClient client = proxyClient(props);
        String url = "http://svc.example.com/rebuild";
        URI uri = URI.create(url);

        // 首次 select 填满快照
        List<Proxy> first = client.proxySelector().select(uri);
        assertThat(first).hasSize(2);
        // 逐个剔除直至快照排空
        fireConnectFailed(client, url, first.get(0));
        fireConnectFailed(client, url, first.get(1));
        assertThat(globalSnapshot()).as("剔除完应排空").isEmpty();

        // 耗尽后 select 重建：恰好 2 个配置代理（若用 addAll 残留在旧空表则另当别论）
        List<Proxy> rebuilt = client.proxySelector().select(uri);
        assertThat(rebuilt).hasSize(2);
        assertThat(globalSnapshot()).hasSize(2);
        assertThat(rebuilt).isNotSameAs(first);

        // 直接重复触发重建（模拟并发/重复重建）：必须整体替换，不能叠加成 4 个
        Method refresh = JevokitOkhttpConfiguration.class.getDeclaredMethod("refreshFromConfig", URI.class, boolean.class);
        refresh.setAccessible(true);
        JevokitOkhttpConfiguration configuration = configuration(props);
        List<?> secondRefresh = (List<?>) refresh.invoke(configuration, uri, true);
        List<?> thirdRefresh = (List<?>) refresh.invoke(configuration, uri, true);
        assertThat(secondRefresh).hasSize(2);
        assertThat(thirdRefresh).hasSize(2);
        assertThat(globalSnapshot()).as("重复重建应整表替换，不堆积重复代理").hasSize(2);
    }

    // ------------------------------------------------------------------
    // ③ all 级 / uri 级：剔除 → 再重建循环
    // ------------------------------------------------------------------

    @Test
    @DisplayName("all 级循环：剔除一个代理全局生效；全部剔空后 select 自动按配置重建")
    void allLevelRemoveThenRebuildCycle() throws Exception {
        OkhttpProperties props = props(OkhttpProperties.CheckLevel.all, PROXY_1, PROXY_2);
        OkHttpClient client = proxyClient(props);
        String urlA = "http://svc-a.example.com/a";
        String urlB = "http://svc-b.example.com/b";
        URI uriA = URI.create(urlA);
        URI uriB = URI.create(urlB);

        List<Proxy> initial = client.proxySelector().select(uriA);
        assertThat(initial).hasSize(2);
        Proxy p1 = initial.get(0);
        Proxy p2 = initial.get(1);

        // 剔除 p1：all 级对所有 uri 生效
        fireConnectFailed(client, urlA, p1);
        assertThat(client.proxySelector().select(uriA)).containsExactly(p2);
        assertThat(client.proxySelector().select(uriB)).as("all 级剔除对其他 uri 同样生效").containsExactly(p2);

        // 剔除 p2：快照排空；再次 select 自动按配置重建（新语义：无需重启）
        fireConnectFailed(client, urlB, p2);
        assertThat(globalSnapshot()).isEmpty();
        List<Proxy> rebuilt = client.proxySelector().select(uriA);
        assertThat(rebuilt).as("排空后按配置重建，已剔除代理恢复").containsExactly(p1, p2);
        assertThat(client.proxySelector().select(uriB)).as("重建后的快照供所有 uri 共享").containsExactly(p1, p2);
    }

    @Test
    @DisplayName("uri 级循环：剔除仅影响目标 uri；目标 uri 排空后重建，其他 uri 快照不受影响")
    void uriLevelRemoveThenRebuildCycle() throws Exception {
        OkhttpProperties props = props(OkhttpProperties.CheckLevel.uri, PROXY_1, PROXY_2);
        OkHttpClient client = proxyClient(props);
        String urlA = "http://svc-a.example.com/a";
        String urlB = "http://svc-b.example.com/b";
        URI uriA = URI.create(urlA);
        URI uriB = URI.create(urlB);

        List<Proxy> snapshotA = client.proxySelector().select(uriA);
        List<Proxy> snapshotB = client.proxySelector().select(uriB);
        assertThat(snapshotA).hasSize(2);
        assertThat(snapshotB).hasSize(2);
        assertThat(uriSnapshots()).containsOnlyKeys(uriA, uriB);
        Proxy p1 = snapshotA.get(0);
        Proxy p2 = snapshotA.get(1);

        // 对 uriA 剔除 p1：uriB 仍保留完整列表（uri 级隔离）
        fireConnectFailed(client, urlA, p1);
        assertThat(client.proxySelector().select(uriA)).containsExactly(p2);
        assertThat(client.proxySelector().select(uriB)).as("uri 级剔除不影响其他 uri").containsExactly(p1, p2);

        // uriB 剔除 p1 后再剔除 p2，仅目标 uri 变化
        fireConnectFailed(client, urlA, p2);
        fireConnectFailed(client, urlB, p1);
        assertThat(uriSnapshots().get(uriA)).isEmpty();
        assertThat(client.proxySelector().select(uriA)).as("uriA 排空后按配置重建").containsExactly(p1, p2);
        assertThat(client.proxySelector().select(uriB)).as("uriB 未被排空，不触发重建").containsExactly(p2);
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static OkhttpProperties props(OkhttpProperties.CheckLevel level, String... hosts) {
        OkhttpProperties props = new OkhttpProperties();
        props.setProxyMode(OkhttpProperties.ProxyMode.always);
        props.setProxyCheckLevel(level);
        props.setProxyHosts(Arrays.asList(hosts));
        props.setConnectTimeout(3);
        props.setReadTimeout(3);
        return props;
    }

    private static JevokitOkhttpConfiguration configuration(OkhttpProperties props) throws Exception {
        JevokitOkhttpConfiguration configuration = new JevokitOkhttpConfiguration();
        Field propertiesField = JevokitOkhttpConfiguration.class.getDeclaredField("properties");
        propertiesField.setAccessible(true);
        propertiesField.set(configuration, props);
        return configuration;
    }

    private static OkHttpClient proxyClient(OkhttpProperties props) throws Exception {
        JevokitOkhttpConfiguration configuration = configuration(props);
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

    /** 触发代理客户端的 connectFailed 回调（监听器经 EventListener.Factory 取出） */
    private static void fireConnectFailed(OkHttpClient client, String url, Proxy proxy) {
        Call call = client.newCall(new Request.Builder().url(url).build());
        EventListener listener = client.eventListenerFactory().create(call);
        listener.connectFailed(call, new InetSocketAddress("127.0.0.1", 8080), proxy,
                Protocol.HTTP_1_1, new IOException("simulated connect failure"));
    }

    @SuppressWarnings("unchecked")
    private static List<Proxy> globalSnapshot() throws Exception {
        Field field = JevokitOkhttpConfiguration.class.getDeclaredField("proxySnapshot");
        field.setAccessible(true);
        return (List<Proxy>) field.get(null);
    }

    @SuppressWarnings("unchecked")
    private static Map<URI, List<Proxy>> uriSnapshots() throws Exception {
        Field field = JevokitOkhttpConfiguration.class.getDeclaredField("uriProxySnapshots");
        field.setAccessible(true);
        return (Map<URI, List<Proxy>>) field.get(null);
    }
}
