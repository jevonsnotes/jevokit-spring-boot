# 变更日志（Changelog）

本仓库遵循[四段式版本号](docs/preferences/pref-version-scheme.md)：前两段对齐 Spring Boot 版本线，第三位为本项目破坏性变更位（递增时第四位归 0），第四位为常规迭代位。

## [未发布]

## [2.7.3.1] — 2026-12-25

### 新增

- **`@Excel` 声明式上传防护（大小上限 / 扩展名白名单，默认关闭；与 3.5.x 同源）**：新增 `maxSize`（Spring DataSize 语法，如 `"5MB"` / `"512KB"` / 纯数字按字节）与 `accept`（允许的扩展名，忽略大小写）两个注解参数，任一非空即在**解析前**按 `ExcelUploadGuard` 做三层校验（扩展名 / MIME / 大小），不合规抛 `ExcelException`（`maxSize` 配置非法直接报错、不静默忽略）；均不配置 = 行为与之前一致。`ExcelUploadGuard` 保留为可独立调用的工具（非 `@Excel` 流程、自定义 MIME 白名单）；`@Excel` 流程的解析早于 Controller 方法体，方法体内调用已晚，故推荐声明式。sample 的 `/excel/importExcelGuarded` 已改为声明式（`@Excel(maxSize = "5MB", accept = "xlsx")`），E2E 覆盖放行/三类拒绝/默认关闭
- **`@ExcelField` 字段列绑定注解（取代 `@BeanField`；与 3.5.x 同源，javax 适配）**：`name`（表头名匹配，最高优先级）/ `index`（0 基列索引直绑）/ `order`（顺序，绑定未被 name/index 占用的列）；混用优先级 name>index>order，全无 name/index 时字段序=列序 1:1（存量零影响）。配套 `@Excel(headerIndex)` 指定表头行（默认首行）适配多行表头；数据行起点 = max(headerIndex+1, ignoreRows)。fail-fast：匹配不到表头、表头重复、显式列被重复绑定均报错。仅 multipart 生效。**`@BeanField` 标记 `@Deprecated` 保留一版**，下一破坏性版本移除。sample：ExcelVo 迁移 `@ExcelField(order)`，新增 `/excel/importExcelByName`（多行表头演示）
- **`ExcelRow<T>` 行号包装（与 3.5.x 同源）**：Controller 参数声明为 `List<ExcelRow<T>>` 时，解析层自动把每行包装为 `ExcelRow<T>`（`getData()` 业务对象、`getRowNum()` Excel 视觉行号，1 基，含被 `ignoreRows` 跳过的表头；JSON 入参取数组序号）；声明为 `List<T>` 的存量端点行为不变。泛型声明不规范时在请求时抛出带具体原因的 `ExcelException`：原始 `List`（未声明泛型）、`List<?>`、`List<ExcelRow>`（内层未带业务泛型——此前会被当作普通行类型，单元格误绑进包装对象本身）、`ExcelRow` 内层为 `Map`/`List`/通配符/泛型嵌套（内层需为具体业务类，按列序绑定字段）、行类型为接口/抽象类/集合/无无参构造器（**声明期**校验：此前空文件时静默返回空列表、有数据行才报错，现统一提前报）（此前原始 List 报 NPE，其余为不易定位的异常）
- **`@Excel(emptyRows)` 空行策略（枚举 `EmptyRows`，与 3.5.x 同源）**：`TRIM_TRAILING`（默认，只去掉最后一个有数据的行之后的空行、中间空行保留）、`DROP_ALL`（去掉全部空行）、`KEEP_ALL`（全部保留，末尾空行得到全空对象）。"空行"指文件里存在但没有数据值的行（仅格式的空白行也算；不存在的行不合成）
- **`@Excel` 新增 `timezone` 与 `datePattern`**（与 3.5.x 同源）：`timezone` 按目标时区解释 Excel 墙钟时间（`UTC` + 东八区 JVM 下 `2026-01-01 00:00` → `2026-01-01T00:00Z`，与 exceljs 口径一致；非法时区名启动即抛）；`datePattern` 控制日期列转 String 的格式（缺省 `yyyy-MM-dd HH:mm:ss`）
- **`ExcelException` 行级定位**（与 3.5.x 同源）：新增 `rowIndex`/`columnIndex`/`fieldName`/`cellValue`（1 基，与 Excel 视觉行列号一致）及对应构造器，解析失败消息改为"行 N 列 M 字段[x] 值[y] 转 Z 失败：原因"；原有构造器定位字段初始化为 -1/null

### 修复

- **jevokit-excel Date→Date 的 timezone 重锚被提前返回短路（与 3.5.x 同源，快照反馈阻断 bug）**：`valueConvert` 的"可赋值即返回"判断对 `Date` 目标字段成立，重锚逻辑被短路——只有 Date→String/Long 生效，主场景 Date→Date 永远按 JVM 时区。修复：重锚移到提前返回之前，并删除 Date 分支内的重复重锚调用。回归：Date→Date / Date→String / Date→Long 与无 timezone 路径均有用例
- **jevokit-excel `@Valid` 改为逐行校验（与 3.5.x 同源）**：Bean Validation 不级联集合元素，对 `List` 整体 `validate()` 对元素 `@NotNull` 等约束是空操作。修复为逐行 `DataBinder.validate()`：`List<T>` 校验元素、`List<ExcelRow<T>>` 校验内层业务对象，错误消息带行号；sample E2E 用真实 Hibernate Validator 验证拒绝
- **同步 3.5.x 线 excel 解析语义修正（含 xlsx 读取器替换，安全/数据正确性相关）**：xlsx 读取改用 POI 官方 SAX（新增 `SheetRowReader`，Java 8 语法版本）——hutool `ExcelUtil.readBySax`（5.8.46）把 sheet 的 "rId 序号 - 1" 当作工作表下标过滤行，隐含 "rId1 = 第一个 sheet" 假设；POI 等程序生成的 xlsx（rId1=sharedStrings、rId3=sheet1）**整表 0 行、不抛异常**。新读取器按文件头分流：xlsx 走 POI 官方 SAX、按 `xl/worksheets/sheetN.xml` 序定位（共享字符串/内联文本/公式缓存值/布尔/错误值/1904 日期系统；全空行跳过、缺 r 属性按顺序顺延），xls（97-2003）仍委托 hutool `Excel03SaxReader`（**xls 导入能力不回退**）；`valueConvert` 重写（Number 经 BigDecimal exact 转换、BigDecimal 最短字面量、基本类型字段 int/double/boolean 包装归一、Boolean→String、String trim、String→Boolean/枚举/日期）；`@Valid` 校验真正生效（此前注释承诺未实现，objectName 为空时兜底）；行级定位异常不再被 `catch (Exception)` 二次包装。回归：excel 模块 29 用例（语义基线 + 格式/边界 + 声明式防护/校验 + 行号/空行策略）全绿，sample ExcelE2ETest 8 用例全绿
- **同步 3.5.x 线 desHelper 三项修复（Feign 循环依赖根因 + 解环 + ready 语义）**：本线的 DesHelper 与 3.5.2.2 死锁修复同源，同样存在① implements ApplicationListener 接口身份引发 Feign 场景容器环（spring-cloud 子上下文事件传播→listener 检索连坐拉起业务权限拦截器依赖链）②构造注入拦截器成环边③ready 门闩名不副实三个问题。修复与 3.5.3.2/3.5.3.3 完全同源：回调改 @EventListener、拦截器 ObjectProvider 延迟解析（刷新完成事件时）、ready 挪至事件末尾最后落。跨线适配：jakarta→javax 注解、ObjectProvider 匿名实现补齐 Spring 5.x 抽象方法。回归：DesHelperCycleBreakTest 等生命周期/解环用例同步搬运，2.7.x 全仓 582 用例零失败
- **jevokit-okhttp 代理缓存共享可变静态集合的安全缺陷（与 3.5.x 同源）**：`JevokitOkhttpConfiguration` 用 **public static 可变集合**缓存代理表（`PROXY_CACHE` ArrayList / `PROXY_CACHE_URI` HashMap）——公开可变引用可被任意代码篡改进程级代理路由（改指向恶意代理即劫持全部出站流量），且 HashMap 并发读写不安全、EventListener 原地 remove 与 select 遍历存在竞态。改为**不可变快照**：`private static volatile List<Proxy> proxySnapshot`（volatile 引用整体替换）+ `private static final ConcurrentHashMap` 存 uri 级不可变列表，select 返回不可变列表、忽略名单直连返回 `Collections.singletonList(NO_PROXY)`；剔除=复制新列表→remove→`unmodifiableList`→替换引用，重建=按配置**整表替换**（顺带修复旧 `resetProxies` 的 `addAll` 累加问题：并发重建会在旧表上堆积重复代理）。行为变化：剔除排空后下次 select 自动按配置重建（旧语义为"剔除后不恢复、重启才重建"，已剔除代理在排空重建后会重新参与）；装配接口与正常请求路径对外行为不变，信任所有证书的取舍保持不动（类注释声明的有意取舍）。同批安全增量四项（均只收紧异常路径，正常路径行为不变）：**①代理认证器 407 护栏**——OkHttp 不区分 407 来自代理还是源站，旧认证器对任意 407 都回发 Basic 凭据、可被不可信源站骗取；现仅对"确信来自代理本身"的 407 回发（非代理路由 route=null/非 HTTP 类型代理、TLS 握手已完成（HTTPS 隧道内）、HTTPS 非 CONNECT 建隧道阶段、请求已带 Proxy-Authorization 仍 407（防重试风暴）四道护栏命中即返回 null 放弃重试，密码 null 兜底空串）；**②proxyHosts 解析防御**——重建改为逐条解析 try/catch，单条坏配置（端口非数字/越界/形态不符）跳过并 warn（只记原因类别不打印配置原值，防代理地址进日志），不再整表抛 NFE/IAE；**③IPv6 字面量支持 + fail-closed**——`[::1]:8080` 形态按 `]` 定界解析（旧 split(":") 会静默丢弃），配置了 proxyHosts 但全部条目无效时 select 抛 `IllegalStateException` 并 error 日志，拒绝静默回落直连（OkHttp 对空代理表回落 NO_PROXY），proxyHosts 本身为空时维持旧语义空表直连不收紧；**④代理凭据不进 toString**——`OkhttpProperties` 的 proxyUsername/proxyPassword 加 `@ToString.Exclude`（@Data 生成的 toString 不再携带明文凭据）。回归：新增 `JevokitOkhttpProxySnapshotTest`（快照不可变、重建整体替换不累加、all/uri 两级"剔除→再重建"循环、公开可篡改字段移除锚定）、`JevokitOkhttpProxyAuthenticatorGuardTest`（MockWebServer 端到端重复 407 第二轮放弃 + 四道护栏 lambda 级逐条 + toString 凭据排除）、`JevokitOkhttpProxyConfigParsingTest`（坏条目跳过、IPv6 解析、全坏 fail-closed 拒直连、空配置维持直连），模块 59 用例全绿。注意：**删除了 public static 的 `PROXY_CACHE`/`PROXY_CACHE_URI` 字段，若外部项目直接引用过这些字段属破坏性变更**（仓库内无引用）

## [2.7.3.0] — 2026-10-14

2.7 线首个版本：自 3.5.2.2 全功能降级至 Spring Boot 2.7.18（**2.7.3.0 ≙ 3.5.2.2 功能全集**），与 3.5 线并行维护。

### 破坏性变更（Breaking）

- **API 命名空间回归 `javax.*`**：全部模块源码从 `jakarta.servlet/persistence/validation/annotation/jws` 回归 `javax.*`（与 Spring Boot 2.7 生态一致；依赖 Maven 坐标保持 jakarta 的 EE8 过渡形态，见文末架构备忘）。自 3.5 线移植业务代码时，需将 `jakarta.servlet` 等 import 同步改回 `javax.*`
- **编译级别降至 Java 8**：`maven.compiler.release=8`，产物字节码 Java 8，运行环境 JDK 8+；构建工具链 JDK 17 交叉编译（构建者无需安装 JDK 8）。源码同步回退 Java 9+ API（`List.of` 家族 / `String.repeat` / `Files.writeString` / `InputStream.readAllBytes` / `Stream.toList` / instanceof 模式匹配等）
- **依赖版本线回退**：

  | 组件 | 3.5 线 | 2.7 线（本版） |
  |---|---|---|
  | Spring Boot | 3.5.16 | 2.7.18 |
  | Spring Framework | 6.x | 5.3.x |
  | Spring Cloud | 2025.0.3 | 2021.0.9 |
  | Camunda（workflow） | 7.23.0 | 7.19.0（javax 线末代；兜底 7.18.0） |
  | CXF（sample jaxws） | 4.1.2 | 3.5.11 |
  | logback | 1.5.x | 1.2.13（Boot 2.7.18 自管） |
  | Tomcat embed | 10.1.x | 9.0.122（root 显式钉版，覆盖 Boot 自管 9.0.83） |
  | Redisson | 3.50.0（spring-data-35） | 3.50.0（spring-data-27：starter 排除传递的 -35，显式引入 -27） |
  | RocketMQ spring / client | 2.3.0 / 5.2.0 | 不变——2.3.0 官方基线即 SB 2.7.18 + client 5.2.0，原生配套 |
  | H2 | 2.2.220 | 2.2.220 保持（与 Camunda 7.19 的兼容性验证安排见"已知行为差异"） |

- **okhttp 模块 `httpStatusSensitive` 配置属性删除**：非 2xx 响应处理语义统一由 `errorMode` 管理——原 `sensitive=true` 使用方改配 `errorMode=throwout`（行为等价，且异常类型不再被包装降级）。该变更将同步 3.5.x 线。

### 废弃（Deprecation）

- **版本属性名拼写修正：`spring.could.version` → `spring.cloud.version`（parent 构建属性面）**：jevokit-parent 中 Spring Cloud 版本属性更正历史拼写笔误，`spring.cloud.version` 为标准属性名；旧名 `spring.could.version` 保留一版作为废弃别名（值链式引用标准名，恒同值），下个大版本（4.0 线）移除。兼容性：经 Maven parent 继承 jevokit-parent、以 `<spring.could.version>` 属性覆盖 Spring Cloud 版本的项目，过渡期覆盖行为不变（版本管理的 spring-cloud-dependencies import 过渡期仍引用旧名）；直接 import `jevokit-dependencies` BOM 的使用方不受影响（BOM import 按 pom 自身解析值生效，不读取使用方属性）。过渡期新配置一律使用 `spring.cloud.version`。解析结果不变：Spring Cloud 仍为 2021.0.9。

### 迁移指引

**自旧版内部定制版本（2.7.2.x 线）迁移的 Boot 2.7 用户**

- Maven 坐标整体替换为 `io.github.jevonsnotes:jevokit-*-spring-boot-starter:2.7.3.0`——旧版工具模块对应 `jevokit-core`、配置模块对应 `jevokit-autoconfigure`、各 starter 按功能名一一对应（历史坐标字样从略，需完整对照可联系维护者）；
- 配置前缀核对：配置键以 `jevokit.*` 为准——旧配置前缀统一将**首段整体替换为 `jevokit`**（其余段不变；更早期历史前缀同理整体替换）。双侧 `CONFIG_PREFIX` 全量对照 9 模块零反例，按功能域对照如下：

  | 功能域 | jevokit 2.7 线前缀 |
  |---|---|
  | 安全防护·XSS 过滤（security-xss） | `jevokit.security.xss.*` |
  | 安全防护·SQL 注入（security-sql-inject） | `jevokit.security.sql-inject.*` |
  | 安全防护·路径穿越（security-path-traversal） | `jevokit.security.path-traversal.*` |
  | 安全防护·代码注入（security-code-inject） | `jevokit.security.code-inject.*` |
  | 操作日志审计（audit-log） | `jevokit.audit.log.*` |
  | 数据脱敏（desensitization） | `jevokit.desensitization.*` |
  | nogen | `jevokit.nogen.*` |
  | api | `jevokit.api.*` |
  | OkHttp 集成（okhttp） | `jevokit.ok.http.*`（注意为 `ok.http` 三段形态，勿误写为 `jevokit.okhttp.*`） |
- **jasypt 加密密文兼容（jasypt 2.1.0 → 3.0.5）**：默认算法由 `PBEWithMD5AndDES` 分叉为 `PBEWITHHMACSHA512ANDAES_256` + 随机 IV（RandomIV）——默认配置下存量密文跨版本互解直接失败。隔离探针实证：两版属性源解析机制在 Boot 2.7.18 下一致（`ENC()` 内联、`@Value`、配置绑定、`spring.config.import`、bootstrap 均无问题），仅算法默认值分叉。存量 2.x 默认生成的 `ENC()` 密文升级后二选一：① 显式配置 `algorithm=PBEWithMD5AndDES` + `iv-generator-classname=org.jasypt.iv.NoIvGenerator`（密码/盐/迭代次数默认值两版一致，存量密文可平滑续用）；② 迁移期以新默认算法重新加密。
- **XSS reject 模式收紧（jsoup 1.15.3 → 1.23.2）**：jsoup 1.17.2 起 Cleaner 新增校验，含未闭合"必需结束标签"的输入（如 `<b>bold`、`<span>abc`）由放行改为拒绝——reject 模式下历史上含未闭合标签的入参会开始抛 `XssException`（只收紧不弱化）；clear/escape 模式 39 场景字节级一致，无感。reject 模式使用方请评估存量入参形态。
- `javax.*` 命名空间与 Boot 2.7 生态天然一致，业务代码通常零改动。

**自 jevokit-spring-boot 3.5.x 切线至 2.7 线的用户**

- 业务代码中直接 import 的 `jakarta.servlet` / `jakarta.annotation` / `jakarta.validation` 等（随 Boot 3 引入）需改回 `javax.*`；
- 配置键迁移：`spring.data.redis.*` → `spring.redis.*`（Boot 3 专属键空间回迁）；
- Redisson：Boot 3 的 `spring.data.redis.ssl.bundle`（SSL bundle 引用）配置形态不受支持，Boot 2.7 的 `spring.redis.ssl`（布尔开关）仍有效；
- logback 由 1.5 降回 1.2：`logback-spring.xml` 按 1.2 语法核对（jevokit 日志脱敏 filter 兼容两代，已验证）；
- 使用 Spring Cloud 的项目需同步降至 2021.0.x 线。

### 已知行为差异（相对 3.5 线）

- redis：不支持 `spring.data.redis.*` 配置空间与 ssl-bundle 形态（`spring.redis.ssl` 布尔仍有效）；
- logback 1.5 → 1.2：自定义 appender/filter 生态按 1.2 API 核对（jevokit 脱敏 filter 与 sample 的 logback-spring.xml 均为 1.2 兼容写法，已预核）；
- workflow：Camunda 7.19 官方支持矩阵仅含 H2 1.4.x，root 保持 H2 2.2.220——H2 2.2.220 下 Camunda schema 自动创建 / 流程部署 / 流程冒烟经实测兼容（R11 已关闭，降级预案归档备用）。

### sample 启动与默认测试集说明（下游用户可见）

sample 主 `application.yml` 默认经 `spring.config.import` 导入随制品入库的 `application-ignore-mq.yml`，默认排除 RocketMQ 官方自动装配（否则 `@RocketMQMessageListener` 监听容器启动即连 name-server，连接失败会中止上下文刷新）——无 RocketMQ 环境（9876 nameserver 不在位）时示例应用可直接启动，默认测试集（`ApplicationTest` + 8 个非 MQ 的 E2E 类）`mvn test` 即全绿，上下文仅需本机 Redis（6379）+ H2 内存自给。演示 RocketMQ 收发（`/rocketmq/test`、7 个 MQ listener）或跑全量测试（`mvn test -DexcludedGroups=` 放开 `@Tag("mq")` 的 `RocketMqE2ETest`）前，移除/注释主 `application.yml` 中对 `application-ignore-mq.yml` 的 import 行恢复装配（连接参数见同文件 `rocketmq` 段）。另经 `optional:file:./application-local.yml` 保留工作目录调试覆盖导入（不入库，文件缺省不影响启动）。

### 修复

- **jevokit-desensitization 日志脱敏链路启动挂起（验收期缺陷 DEF-1）**：logback 脱敏过滤器在日志事件中调用容器 `getBean`（"日志路径容器依赖"反模式，见文末架构备忘），Boot 2.7 线上下文刷新窗口内与 redisson 等异步 bean 创建形成三方循环等待，可致启动/JVM 挂起。修复为静态引用两阶段发布（`@PostConstruct` 发布配置类引用 + `ContextRefreshedEvent` 经容器发布代理实例保 AOP 语义），日志链路零容器依赖。**下游用户行为无变化**：引用未发布时 fail-open 直通，保持"脱敏失败绝不阻断日志输出"既有语义。
- **jevokit-security-xss javascript 协议混淆绕过堵住（安全修复）**：`HtmlSafeList` 对 `src`/`href` 的 javascript 协议检查原按解码值字面前缀匹配，`java&#9;script:`、`jav&#x0A;ascript:`、`java&#115;cript:` 等实体/控制符混淆形态可绕过判定——jsoup 解析属性时按 HTML 规范完成一次实体解码，值中残留 \t、\n 等控制符，而浏览器 URL 解析会剥除这些字符后按 `javascript:` scheme 执行，构成 XSS 注入入口。修复为规范化后判定：`Locale.ROOT` 小写 + 剥除值内 \t\r\n + trim 首尾控制符（与浏览器 URL 解析器规范化行为对齐），混淆载荷在 clear 净化 / escape 转义 / reject 判定三模式一并堵住。只收紧不弱化：相对路径、锚点、含 `&` 与 `&#` 字面量的 query、http/https URL 判定不受影响（不误伤边界有固化用例）。
- **兼容性 API 恢复（jevokit-core）**：`OkHttpStatusRuntimeException.ofThrow(Integer, String, String)` 三参重载恢复（响应体置空串，兼容历史调用形态）；`RequestContentCachingRequestWrapper.getContentAsString()` 恢复（按请求声明字符集解码缓存体，未声明/非法字符集兜底 UTF-8，语义与表单体解析一致）——两个既有公开入口回归，使用方升级零改动。
- **jevokit-audit-log 审计降级契约修复**：`DefaultAuditLogProcessor` 类注释承诺"DB 模式下无 `AuditLogDao`（无 DB 环境）时静默跳过"，实际代码中 hutool `getBean` 缺 bean 即抛 `NoSuchBeanDefinitionException`——原 `if(x != null)` 判空为死分支，无 DB 环境的每个审计请求都会抛异常。改 `getBeanProvider().getIfAvailable()` 判空降级后，"无 DB 环境静默跳过"的既有契约真正生效。

### 内部改进（对使用方零影响）

- **运行期 `getBean` 同类加固与静态状态生命周期管理**：全仓运行期 `SpringUtil.getBean` 逐一定性处置——3 处消除（`AuditLogFilter` 事件匹配改装配期注入字段直读、`BzNoHelper` 单例自引用 `_this()` 消除、`JevokitRedisConfiguration` 缺省键生成器构造注入替代）、4 处保持惰性方法并附定性注释（`AuditLogDao`/`BaseAutoDao`/`NoGenDao`/`TokenStrategy`，调用均在容器刷新完成后，不构成等待环）、2 处按两阶段发布定式改造（`OkHttpUtil` 静态门面 of() 家族：`ContextRefreshedEvent` 发布/`ContextClosedEvent` 清理，公共 API 不变）。

### 架构备忘（维护者查证）

- **R6 版本下限边界**：本线自动配置注册采用 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`（17 个模块）。该机制自 Boot 2.7 引入——若未来再降至 2.6 及以下将失去读取支持，需整体回退 `META-INF/spring.factories` 注册方式。
- **D2 依赖坐标的 EE8 形态（坐标 jakarta、包名 javax）**：2.7 线依赖坐标沿用 jakarta 命名空间、实际包名为 javax 的过渡版本（Jakarta EE 8 形态，2.7 时代生态普遍如此）：`jakarta.servlet-api`（javax.servlet）、`jakarta.persistence-api` 2.2.3（javax.persistence）、`jakarta.annotation-api` 1.3.5（javax.annotation）、`jakarta.jws-api` 2.1.0（javax.jws）、`jakarta.xml.bind-api` 2.3.3（javax.xml.bind）、`jakarta.validation-api` 2.0.2（javax.validation）。坐标空间保留 jakarta 为未来向 3.x 线迁移预留平滑路径；注意个别坐标版本号高于包名直觉（如 jws-api 2.1.0 实为 javax.jws 包），以 jar 实测为准。
- **"日志/回调线程路径触碰容器"反模式（验收期 DEF-1 根因，kit 规范候选）**：logback filter 等日志链路在事件处理中调用 `SpringUtil.getBean`——上下文刷新期 main 线程持单例锁创建 bean，任意异步线程此刻打日志即阻塞在锁上；若 main 所等 future 的完成方恰为被阻塞线程，成三方循环等待、JVM 永久挂起。定式修复=静态引用两阶段发布（配置类引用先行、刷新完成后经容器发布实例）+ 日志链路未发布 fail-open + 非日志链路保持容器查找原语义。完整机理、已知边界（static 状态无 ContextClosedEvent 清理联动）与同类加固点清单见本变更 design §4 第 11 条（`openspec/changes/downgrade-spring-boot-2-7-18/design.md`）。
- **redisson starter 双注册装配形态（redisson-spring-boot-starter 3.50.0，2.7 线特有）**：V1 `RedissonAutoConfiguration`（`META-INF/spring.factories` 注册）与 V2 `RedissonAutoConfigurationV2`（`AutoConfiguration.imports` 注册，extends V1）在 Boot 2.7.18 下双注册共存，`@ConditionalOnMissingBean` 条件背离后 V2 单 bean 生效（eng-2 实证：fat jar 与测试上下文 bean 源均确认 V2；因 V2 继承 V1，运行期栈帧类名必显 V1，勿以栈帧行类名判定装配来源）——排查 redisson 装载问题以 V2 为实际入口。

## [3.5.2.1] — 2026-10-08

### 构建（对使用方零影响）

- **BOM 并入主 reactor，发布流程单 bundle 化**：jevokit-parent 直接继承 spring-boot-starter-parent，jevokit-dependencies 降级为兼容薄壳 module（坐标与版本管理语义不变，import 姿势不变）；发布由"BOM 先行 + 主包后至"两步半简化为一次 deploy 一次 Publish
- 插件基线随 Boot parent 统一（compiler 3.14.1 等），删除手动钉版

## [3.5.2.0] — 2026-09-24

### 破坏性变更（Breaking）

- **jevokit.crypto 启动校验默认开启**：新增 jevokit.crypto.startup-check（默认 true），四密钥任一缺失时启动即失败（异常一次性列出全部缺失键）；不配置密钥也能启动的旧行为需显式配 startup-check=false 退回
- 密钥读取入口统一：SecurityUtil.getSm4Key() 等统一入口（requireKey 语义），DesUtil 不再直读配置

### 修复

- **jevokit-core 容器中立**：两个 request wrapper 去除对 Tomcat 内部类（B2CConverter / coyote.Constants）的依赖，pom 删 tomcat-embed-core 换显式 jakarta.servlet-api（provided）——Jetty/Undertow 项目不再有 NoClassDefFoundError 风险

## [3.5.1.0] — 2026-09-21

### 破坏性变更（Breaking）

- **配置前缀 `spkit.*` 全量更名为 `jevokit.*`**：所有 starter 的配置键前缀统一为家族令牌（如 `spkit.xss.enabled` → `jevokit.xss.enabled`），四层命名（坐标/前缀/包名/类名）全部归一 jevokit 系。升级自 3.5.0.0 的项目需要把配置文件中的 `spkit:` 前缀整体替换为 `jevokit:`。

### 版本语义

- 自本版起版本号语义固化为四段式：前两段对齐 Spring Boot 版本线，第三位为破坏性变更位（本版 3.5.0.0 → 3.5.1.0 即第三位 +1），第四位为常规迭代位。

## [3.5.0.0] — 2026-09-21

首个发布到 Maven Central 的版本（Spring Boot 3.5.x / JDK 17）。

### 新增

- **公共基座**：`jevokit-core`（通用工具 + SM2/SM4/RSA/AES 加解密）、`jevokit-autoconfigure`（自动装配基座 + `jevokit.*` 配置基础设施）
- **安全加固（8 个 starter）**：
  - XSS 防护（`jevokit-security-xss`）：按 URL 拦截请求/响应，clear 清洗 / escape 转义 / reject 拒绝三模式
  - SQL 注入防护（`jevokit-security-sql-inject`）：污染正则表清洗/拒绝，支持自定义规则
  - 路径遍历防护（`jevokit-security-path-traversal`）
  - 代码注入检测（`jevokit-security-code-inject`）：规则命名空间 + `CodeInjectUtil.isSafe(...)`
  - 已知漏洞加固（`jevokit-security-web-fixed`）：禁用 `HttpInvokerServiceExporter`（CVE-2016-1000027）
  - 一键聚合（`jevokit-security-all`）
  - JSecure 接口安全（`jevokit-api`）：加签验签、防重放、SM2/SM4 国密混合加解密、统一请求响应体（`@JSecureApi`）
  - 配置加密（`jevokit-jasypt`）：`ENC(...)` 密文自动解密
- **合规（2 个 starter）**：
  - 数据脱敏（`jevokit-desensitization`）：注解（`@DstProperty`/`@Desensitization`）与属性规则匹配，覆盖传输对象与 logback 日志脱敏（标准 filter 形式，挂任意 appender）
  - 审计日志（`jevokit-audit-log`）：事件规则/注解驱动，支持 DB（自动建表）与日志文件持久化
- **数据（3 个 starter）**：
  - Redis 增强（`jevokit-redis`）：`@Lock` 分布式锁、随机过期缓存（防雪崩/击穿）、token 策略
  - 分布式单号生成（`jevokit-nogen`）：redis + db 号段模式，支持 mysql / pg，实测约 40000 tps
  - Excel 导入（`jevokit-excel`）：`@Excel` 参数绑定，自动解析文件 / JSON 上传
- **集成（3 个 starter）**：RocketMQ 收发封装（`jevokit-rocketmq`）、OkHttp 正向代理客户端（`jevokit-okhttp`，多代理自动切换）、Camunda 7 工作流（`jevokit-workflow`）
- **BOM**：`jevokit-dependencies` 统一全家版本管理（继承 spring-boot-starter-parent 3.5.16）

### 修复（发布前质量基线）

- 依赖组件安全升级 12 项：FastJSON 2.0.53、XStream 1.4.21、Commons Text 1.12.0、PostgreSQL JDBC 42.6.0、Hutool 5.8.46、jsoup 1.23.2、Netty 4.1.119.Final、POI 5.4.1、Woodstox 6.5.1、BouncyCastle 1.86、Redisson 3.50.0，SnakeYAML 交由 Spring Boot 管理（2.4）
- `JSecureContext` 三个 ThreadLocal 请求结束不清理——线程池复用会串终端配置/交易号（拦截器 afterCompletion 兜底清理）
- `AuditLogFilter` 异常路径 ThreadLocal 清理缺失（`chain.doFilter` try/finally 兜底）
- surefire 测试报告中文乱码（JVM file.encoding=GBK 与报告 UTF-8 声明错配）
- jsoup 1.23.x 兼容：`Safelist#isSafeAttribute` 覆写可见性随父类提升为 public
