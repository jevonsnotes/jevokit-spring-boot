# 变更日志（Changelog）

本仓库遵循[四段式版本号](docs/preferences/pref-version-scheme.md)：前两段对齐 Spring Boot 版本线，第三位为本项目破坏性变更位（递增时第四位归 0），第四位为常规迭代位。

## [未发布]

## [3.5.3.4] — 2026-12-25

### 新增

- **`@Excel` 声明式上传防护（大小上限 / 扩展名白名单，默认关闭）**：新增 `maxSize`（Spring DataSize 语法，如 `"5MB"` / `"512KB"` / 纯数字按字节）与 `accept`（允许的扩展名，忽略大小写）两个注解参数，任一非空即在**解析前**按 `ExcelUploadGuard` 做三层校验（扩展名 / MIME / 大小），不合规抛 `ExcelException`（`maxSize` 配置非法直接报错、不静默忽略）；均不配置 = 行为与之前一致。`ExcelUploadGuard` 保留为可独立调用的工具（非 `@Excel` 流程、自定义 MIME 白名单）；`@Excel` 流程的解析早于 Controller 方法体，方法体内调用已晚，故推荐声明式。sample 的 `/excel/importExcelGuarded` 已改为声明式（`@Excel(maxSize = "5MB", accept = "xlsx")`），E2E 覆盖放行/三类拒绝/默认关闭
- **`@ExcelField` 字段列绑定注解（取代 `@BeanField`）**：`name`（表头名匹配，最高优先级）/ `index`（0 基列索引直绑）/`order`（顺序，绑定未被 name/index 占用的列）；混用时优先级 name>index>order，全无 name/index 时字段序=列序 1:1（与旧语义一致，存量零影响）。配套 `@Excel(headerIndex)` 指定表头行（0 基视觉行号，默认首行）适配多行表头；name 模式下数据行起点 = max(headerIndex+1, ignoreRows)。fail-fast：匹配不到表头（报错列出可用表头，超 10 个截断）、表头重复（指出两列，提示改用 index）、显式列被重复绑定（指出冲突字段）。仅 multipart 生效，JSON 请求体按 JSON 键与字段名绑定不变。**`@BeanField` 标记 `@Deprecated` 保留一版**（两注解同时识别，同字段并存时 `@ExcelField` 优先），下一个破坏性版本（3.5.4.x / 2.7.4.x）移除。sample：ExcelVo 迁移至 `@ExcelField(order)`，新增 `/excel/importExcelByName`（多行表头 headerIndex=1 + name 绑定演示）
- **`ExcelRow<T>` 行号包装（需要真实行号时）**：Controller 参数声明为 `List<ExcelRow<T>>` 时，解析层自动把每行包装为 `ExcelRow<T>`（`getData()` 业务对象、`getRowNum()` Excel 视觉行号，1 基，含被 `ignoreRows` 跳过的表头；JSON 入参取数组序号）；声明为 `List<T>` 的存量端点行为不变。泛型声明不规范时在请求时抛出带具体原因的 `ExcelException`：原始 `List`（未声明泛型）、`List<?>`、`List<ExcelRow>`（内层未带业务泛型——此前会被当作普通行类型，单元格误绑进包装对象本身）、`ExcelRow` 内层为 `Map`/`List`/通配符/泛型嵌套（内层需为具体业务类，按列序绑定字段）、行类型为接口/抽象类/集合/无无参构造器（**声明期**校验：此前空文件时静默返回空列表、有数据行才报错，现统一提前报）（此前原始 List 报 NPE，其余为不易定位的异常）
- **`@Excel(emptyRows)` 空行策略（枚举 `EmptyRows`）**：`TRIM_TRAILING`（默认，只去掉最后一个有数据的行之后的空行、中间空行保留）、`DROP_ALL`（去掉全部空行）、`KEEP_ALL`（全部保留，末尾空行得到全空对象）。"空行"指文件里存在但没有数据值的行（仅格式的空白行也算；不存在的行不合成）
- **`@Excel` 新增 `timezone` 与 `datePattern`**：`timezone` 按目标时区解释 Excel 中的墙钟时间（取 JVM 本地墙钟字段、按目标区重建，`UTC` + 东八区 JVM 下 `2026-01-01 00:00` → `2026-01-01T00:00Z`，与 exceljs 口径一致；非法时区名启动即抛）；`datePattern` 控制日期列转 String 的格式（缺省 `yyyy-MM-dd HH:mm:ss`）
- **`ExcelException` 行级定位**：新增 `rowIndex`/`columnIndex`/`fieldName`/`cellValue`（1 基，与 Excel 视觉行列号一致）及对应构造器，解析失败消息改为"行 N 列 M 字段[x] 值[y] 转 Z 失败：原因"，详细原因仍落日志；原有构造器定位字段初始化为 -1/null

### 修复

- **jevokit-excel Date→Date 的 timezone 重锚被提前返回短路（快照反馈阻断 bug）**：`valueConvert` 的"可赋值即返回"判断对 `Date` 目标字段成立，重锚逻辑被短路——只有 Date→String/Long 生效，主场景 Date→Date 永远按 JVM 时区。修复：重锚移到提前返回之前，并删除 Date 分支内的重复重锚调用（否则二次偏移）。回归：Date→Date / Date→String / Date→Long 三条路径与无 timezone 路径均有用例
- **jevokit-excel `@Valid` 改为逐行校验（此前对元素约束实际不生效）**：Bean Validation 不会级联集合元素，对 `List` 整体 `validate()` 对元素的 `@NotNull` 等约束是空操作（此前用例用"一律拒绝"的自定义校验器验证，掩盖了这一点）。修复为逐行 `DataBinder.validate()`：`List<T>` 校验元素、`List<ExcelRow<T>>` 校验内层业务对象，错误消息带行号聚合抛出。回归：sample E2E 用真实 Hibernate Validator（缺 `ExcelVo.date` 必填列）验证拒绝
- **jevokit-excel 解析语义修正与校验补齐**：
  1. **Excel 读取器替换 + 格式覆盖（新增 `SheetRowReader`）**：hutool `ExcelUtil.readBySax`（5.8.46）把 sheet 的 "rId 序号 - 1" 当作工作表下标过滤行，隐含 "rId1 = 第一个 sheet" 假设——仅对 Excel/WPS 生成的文件成立；POI 等程序生成的 xlsx（rId1=sharedStrings、rId3=sheet1）序号减一后与行过滤下标对不上，**整表 0 行、不抛异常**（生产数据处理类风险：拿到空列表而非报错）。新读取器按文件头分流：xlsx 走 POI 官方 SAX、按 `xl/worksheets/sheetN.xml` 序定位（共享字符串/内联文本/公式缓存值/布尔/错误值/1904 日期系统；全空行跳过、缺 r 属性按顺序顺延），xls（97-2003）仍委托 hutool `Excel03SaxReader`（该格式无上述问题，行为与替换前一致，**xls 导入能力不回退**）
  2. **`valueConvert` 重写**：数值列统一走 BigDecimal 精确转换（Integer/Long/Short/Byte 溢出或小数损失即抛，不再静默截断）；BigDecimal 采用最短字面量语义（`123.0` 归一为 `123`）；数值文本支持 Boolean/枚举/日期解析；String 目标统一 trim（Excel 文本首尾空格为录入噪声，与环境变量的刻意空格语义不同）
  3. `@Valid` 校验补齐（对集合元素的实际修正见本节上方的逐行校验条目）
  4. 行级定位异常不再被 `catch (Exception e)` 二次包装成"仅 cause 消息"，定位字段直达调用方

- **jevokit-okhttp 代理缓存共享可变静态集合的安全缺陷**：`JevokitOkhttpConfiguration` 用 **public static 可变集合**缓存代理表（`PROXY_CACHE` ArrayList / `PROXY_CACHE_URI` HashMap）——公开可变引用可被任意代码篡改进程级代理路由（改指向恶意代理即劫持全部出站流量），且 HashMap 并发读写不安全、EventListener 原地 remove 与 select 遍历存在竞态。改为**不可变快照**：`private static volatile List<Proxy> proxySnapshot`（volatile 引用整体替换）+ `private static final ConcurrentHashMap` 存 uri 级不可变列表，select 返回不可变列表、忽略名单直连返回 `Collections.singletonList(NO_PROXY)`；剔除=复制新列表→remove→`unmodifiableList`→替换引用，重建=按配置**整表替换**（顺带修复旧 `resetProxies` 的 `addAll` 累加问题：并发重建会在旧表上堆积重复代理）。行为变化：剔除排空后下次 select 自动按配置重建（旧语义为"剔除后不恢复、重启才重建"，已剔除代理在排空重建后会重新参与）；装配接口与正常请求路径对外行为不变，信任所有证书的取舍保持不动（类注释声明的有意取舍）。同批安全增量四项（均只收紧异常路径，正常路径行为不变）：**①代理认证器 407 护栏**——OkHttp 不区分 407 来自代理还是源站，旧认证器对任意 407 都回发 Basic 凭据、可被不可信源站骗取；现仅对"确信来自代理本身"的 407 回发（非代理路由 route=null/非 HTTP 类型代理、TLS 握手已完成（HTTPS 隧道内）、HTTPS 非 CONNECT 建隧道阶段、请求已带 Proxy-Authorization 仍 407（防重试风暴）四道护栏命中即返回 null 放弃重试，密码 null 兜底空串）；**②proxyHosts 解析防御**——重建改为逐条解析 try/catch，单条坏配置（端口非数字/越界/形态不符）跳过并 warn（只记原因类别不打印配置原值，防代理地址进日志），不再整表抛 NFE/IAE；**③IPv6 字面量支持 + fail-closed**——`[::1]:8080` 形态按 `]` 定界解析（旧 split(":") 会静默丢弃），配置了 proxyHosts 但全部条目无效时 select 抛 `IllegalStateException` 并 error 日志，拒绝静默回落直连（OkHttp 对空代理表回落 NO_PROXY），proxyHosts 本身为空时维持旧语义空表直连不收紧；**④代理凭据不进 toString**——`OkhttpProperties` 的 proxyUsername/proxyPassword 加 `@ToString.Exclude`（@Data 生成的 toString 不再携带明文凭据）。回归：新增 `JevokitOkhttpProxySnapshotTest`（快照不可变、重建整体替换不累加、all/uri 两级"剔除→再重建"循环、公开可篡改字段移除锚定）、`JevokitOkhttpProxyAuthenticatorGuardTest`（MockWebServer 端到端重复 407 第二轮放弃 + 四道护栏 lambda 级逐条 + toString 凭据排除）、`JevokitOkhttpProxyConfigParsingTest`（坏条目跳过、IPv6 解析、全坏 fail-closed 拒直连、空配置维持直连），模块 59 用例全绿。注意：**删除了 public static 的 `PROXY_CACHE`/`PROXY_CACHE_URI` 字段，若外部项目直接引用过这些字段属破坏性变更**（仓库内无引用）

## [3.5.3.3] — 2026-11-11

### 修复

- **jevokit-api `JSecureUploadGuard` 在 actuator 环境下双映射 NoUnique 启动失败（3.5.3.0 引入）**：上传裸奔检测防线按具体类型 `RequestMappingHandlerMapping` 注入 ObjectProvider 并在启动尾期 `ifAvailable`——actuator 环境下 `controllerEndpointHandlerMapping` 亦为该类型子类，双命中抛 `NoUniqueBeanDefinitionException`。修复为注入 BeanFactory 按**标准 bean 名** `requestMappingHandlerMapping` 精确获取（子类 bean 不再参与匹配；无 Web 环境该名不存在时跳过，原语义保留）。该问题在 3.5.3.0/3.5.3.1 期间被 desHelper 循环环遮挡未暴露，环修复（3.5.3.2）后启动前进至此处才显现。回归：双同类型映射 bean 并存场景按名取、防线检出能力不降（模块 171 用例）

## [3.5.3.2] — 2026-11-11

### 修复

- **jevokit-desensitization `DesHelper` 的 ApplicationListener 接口身份引发 Feign 场景容器环（3.5.2.2 回归，根因修复）**：3.5.2.2 死锁改造让 `DesHelper implements ApplicationListener<ContextRefreshedEvent>`——该接口身份使其进入事件多播器的 listener 检索名单，Spring Cloud `refreshEventListener` 装配期触发检索时连坐拉起业务权限拦截器（`SensitizationPowerInterceptor` 实现）的依赖链（拦截器→业务 service→Feign client→client 创建又经同路径要拦截器），形成容器环、应用启动失败；3.5.3.1 的 Provider 延迟只消除了环中的 desHelper 节点（环①→环②），业务环仍在。修复：回调改为 `@EventListener` 注解（语义完全相同，不进 listener bean 名单）。版本对照实验（Boot 3.5.16 + spring-cloud-openfeign 4.3.3 最小工程复现）：3.5.2.1 启动成功 / 3.5.2.2 环 / 3.5.3.1 环 / 修复版启动成功

## [3.5.3.1] — 2026-11-11

### 修复

- **jevokit-desensitization `desHelper` 容器循环依赖解环**：`desHelper` 的 bean 方法原本**构造注入** `SensitizationPowerInterceptor`——业务自定义拦截器（常注入带 Feign 的业务 service，而 Feign 侧配置又用 desHelper）与该边闭合即成容器环，应用启动失败（`BeanCurrentlyInCreationException`）。修复为 `ObjectProvider` 延迟解析：desHelper 构造期只依赖自身配置（环的 kit 侧边消失，业务链无论怎么绕都不成环），拦截器延至 `ContextRefreshedEvent`（单例锁已释放、容器完全就绪）懒解析发布到静态引用——DEF-1 死锁防御语义不变（`@PostConstruct` 阶段不碰业务 bean）；未覆盖时 provider 落 `@ConditionalOnMissingBean` 缺省实现，行为与直注入一致。窗口语义变化：init 到刷新完成之间全部静态入口按未就绪语义处理（desensitizeLog/View fail-fast、日志对象链路 fail-open、checkPower 安全默认 false）——容器刷新完成前不接流量，实际无影响。配套把 `ready` 门闩从 `@PostConstruct` 挪至事件回调末尾最后落（此前窗口期 ready=true 但实例未发布，就绪断言名不副实：过了断言却拿 null 实例靠判空 fail-open 兜底），现在 ready=true 严格等价于"全部静态引用已发布、静态入口可用"。另补直传拦截器的便捷构造（测试/无容器直构场景，发布时序仍走事件）。回归：`DesHelperCycleBreakTest` 复刻"业务拦截器→业务 service→desHelper"闭环形态，解环后上下文正常启动且业务拦截器经事件发布生效

## [3.5.3.0] — 2026-11-04

### 新增

- **JSecure 上传文件无感加密（场景六）**：`UploadChannel.add(..., encrypt=true)` 传入明文，客户端内部以终端 SM4 密钥 SM4-CBC 加密（随机 IV 前缀、字节级二进制安全）后作为文件 part；`digest` 按加密前明文计算、`size` 为密文字节数、条目新增 `encrypted` 标志（签名信封内不可伪造）。服务端校验链对加密条目：size 比对（密文）→ 解密 → 按明文复核 digest → 明文填充条目 `plainContent`（transient，不进信封）——Controller 单 meta 参数即可直接拿明文（无感解密），该形态下文件 part 名无需固定（服务端识别一切非 meta 的文件 part）；`upload-digest-verify=false` 仅豁免摘要复核，解密与明文注入恒执行；加密条目仅支持 push
- **JSecure 文件上传（`jevokit-api`）**：`@JSecureApi` 端点支持 multipart 双参数形态（`meta` 加密信封 + `files` 文件 part），业务体 `JSecureUploadDto<B, F>`（业务数据 + 文件清单）由协议链无感校验——元数据层（fileId 字符集白名单/format 白名单/size 上限/条目数对齐）、内容层（按 filename=fileId 对齐 part 后摘要比对）、pull 模式（URL 域名白名单 SSRF 防线 + 拉取后摘要复核）、refer 模式（业务钩子存在性校验）。客户端统一门面 `JSecureClient`：`post()` JSON 通道与 `upload()` 上传通道（`.add()/.pull()/.refer()/.entry()` 混合组包，默认 hutool 载体，可注入自定义载体）。摘要算法支持 sha256/sm3/md5 三种（`digestAlg` 字段分派，md5 仅遗留互操作场景建议显式放开），终端可配 `upload-digest-algorithms` 收紧允许范围（fail-closed，范围外拒绝并提示允许清单；范围配置与全集求交，笔误名收窄不扩权；refer 条目不受范围牵连）；`upload-digest-verify` / `upload-size-verify` 两开关可分别关闭摘要/大小**一致性**校验（`upload-max-size` 单文件上限与 pull 下载内存封底恒生效，不被开关豁免）；`upload-max-file-count` 单请求条目数上限（缺省 20，防聚合放大，0/负数不限制）。启动期顾问 `JSecureUploadStartupAdvisor` 对弱化决策（校验开关关闭）与配平失当（容器 `spring.servlet.multipart.max-file-size` > `upload-max-size`、算法范围含笔误名）打 WARN 留痕。删除已废弃的 `JSRequestExecutor`/`JSecureUploadBuilder`（均未发布过）。协议自实现参考：`JSecureProtocolDemo`（单文件、bcprov+fastjson2，可直接交付对接方）

### 破坏性变更（Breaking）

- **上传 DTO 字段与条目类更名**：`JSecureUploadDto` 的 `files` 字段更名为 `fileDetails`（信封明文键同步 `"files"` → `"fileDetails"`），条目类 `JSecureUploadFileDto` 更名为 `JSecureUploadFileDetailDto`——与 multipart 文件 part（part 名固定 `files`，承载文件字节）从命名上区分：前者是信封明文里的文件明细清单（元数据），后者是 wire 上的文件字节 part，二者按 fileId 对齐。均为 3.5.3.0 开发中命名（未随任何版本发布过），使用方无感
- **`jevokit.api.client[].fetch-url-whitelist` 更名为 `upload-fetch-url-whitelist`**：原名为 3.5.3.0 开发中引入（未随任何版本发布过），归入 upload 配置族（与 `upload-max-size` / `upload-format-whitelist` / `upload-digest-algorithms` 等同前缀），语义更清晰；使用方无感（无已发布版本携带旧名）
- **SM2 签名字符集配置化（`jevokit.crypto.charset`，默认 UTF-8）**：`SecurityUtil` 的 SM2 签名/验签原文取字节与 AES/SM4 密钥字符串转字节不再跟随 JVM 默认字符集（平台相关，GBK 平台 + 中文报文必验签失败），统一由新增配置 `jevokit.crypto.charset` 决定（`CryptoProperties` 新增 `charset` 字段并注入 `SecurityUtil.init`；非法字符集名应用启动即失败，该 fail-fast 不受 `startup-check` 开关管辖）。行为变更说明：JVM 默认字符集即 UTF-8 的环境（JDK 18+、主流 Linux 部署）行为不变；JVM 默认字符集非 UTF-8 的环境（如 Windows JDK 17 + zh_CN 即 GBK），SM2 签名字节口径由"跟随 JVM 默认"变为"默认 UTF-8"。迁移指引：中文报文且签名两端同为非 UTF-8 默认字符集的存量对接（原"碰巧两端都是 GBK"能互通的场景），升级后需两端显式配置相同字符集（如 `jevokit.crypto.charset=GBK`）；验签互通始终要求两端配置一致，任一端不同、含非 ASCII 报文即验签失败（纯 ASCII 报文两种字符集字节相同，不受影响）。SM4/AES 密文内的明文编码由底层固定 UTF-8，不受本配置影响；RSA 密钥为 Base64 解析、不涉字符集转换，亦不受影响

## [3.5.2.2] — 2026-10-14

### 破坏性变更（Breaking）

- **jevokit-okhttp 删除 `jevokit.ok.http.http-status-sensitive` 配置项**：非 2xx 响应处理语义统一由 `errorMode` 管理——原 `http-status-sensitive: true` 使用方改配 `error-mode: throwout`（行为等价，非 2xx 抛 OkHttpStatusRuntimeException 且携带 code/url/body）；quiet/log 模式吞错语义不变（文本路径返回错误体、字节/流路径返回 null）

### 废弃（Deprecation）

- **版本属性名拼写修正：`spring.could.version` → `spring.cloud.version`（parent 构建属性面）**：jevokit-parent 中 Spring Cloud 版本属性更正历史拼写笔误，`spring.cloud.version` 为标准属性名；旧名 `spring.could.version` 保留一版作为废弃别名（值链式引用标准名，恒同值），下个大版本（4.0 线）移除。兼容性：经 Maven parent 继承 jevokit-parent、以 `<spring.could.version>` 属性覆盖 Spring Cloud 版本的项目，过渡期覆盖行为不变（版本管理的 spring-cloud-dependencies import 过渡期仍引用旧名）；直接 import `jevokit-dependencies` BOM 的使用方不受影响（BOM import 按 pom 自身解析值生效，不读取使用方属性）。过渡期新配置一律使用 `spring.cloud.version`。解析结果不变：Spring Cloud 仍为 2025.0.3。

### 修复

- **XSS 安全修复**：`HtmlSafeList` 的 javascript 协议检查改为规范化后判定（小写 + 剥除值内 \t\r\n + trim 首尾空白），堵住 `java&#9;script:` 等实体/控制符/首部空格混淆形态绕过 `src`/`href` 拦截的漏洞；相对路径、锚点、`data:;base64` 图片特例等既有放行行为不变
- **jevokit-desensitization 日志脱敏链路容器依赖死锁修复（安全相关）**：logback 脱敏过滤器在任意线程的日志事件上调用容器 `getBean` 取 DesHelper 与配置（"日志路径容器依赖"反模式），上下文刷新期间 main 线程持单例锁创建 bean（如 redisson 连接回调打日志即触发）时，getBean 阻塞在单例锁上，若被阻塞者恰是 main 所等 future 的完成方即形成三方循环等待，可致启动/JVM 永久挂起。修复为静态引用两阶段发布（`@PostConstruct` 发布配置引用 + `ContextRefreshedEvent` 经容器发布实例代理保 AOP 语义），日志链路对容器零依赖；实例未发布/上下文关闭时按既有语义 fail-open/fail-fast，"脱敏失败绝不阻断日志输出"不变。`DesUtil` 配置查找按链路分治：日志链路只读静态引用，其余链路保持容器查找（失败降级 null，掩码算法回落 BASIC）。另补 `ContextClosedEvent` 清理静态引用（spring-test 多上下文/热重启下旧上下文残留引用不再被误用），附带修复 `checkPower` 关闭竞态窗口的潜在 NPE（引用快照判空，安全默认无权限）

### 内部改进（对使用方零影响）

- **运行期 `getBean` 同类加固与静态状态生命周期管理**：全仓运行期 `SpringUtil.getBean` 逐一定性处置——3 处消除（`AuditLogFilter` 事件匹配改装配期注入字段直读、`BzNoHelper` 单例自引用 `_this()` 消除、`JevokitRedisConfiguration` 缺省键生成器构造注入替代）、4 处保持惰性方法并附定性注释（`AuditLogDao`/`BaseAutoDao`/`NoGenDao`/`TokenStrategy`，调用均在容器刷新完成后，不构成等待环）、2 处按 DEF-1 两阶段发布定式改造（`OkHttpUtil` 静态门面 of() 家族 `ContextRefreshedEvent` 发布/`ContextClosedEvent` 清理，公共 API 不变）。顺带修复 `DefaultAuditLogProcessor` 降级契约死分支：类注释承诺无 `AuditLogDao`（无 DB 环境）时静默跳过，实际 hutool `getBean` 缺 bean 即抛异常——改 `getBeanProvider` 判空降级后契约真正生效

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
