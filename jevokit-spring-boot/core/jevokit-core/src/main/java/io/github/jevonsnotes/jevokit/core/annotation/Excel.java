package io.github.jevonsnotes.jevokit.core.annotation;

import java.lang.annotation.*;


/**
 * Excel 上传参数绑定注解：标注在 Controller 方法的 List 参数上，由 jevokit-excel 的 ExcelResolver
 * 把上传内容解析为行对象列表注入该参数。支持两种提交格式——multipart 文件上传（SAX 流式读取）
 * 与 JSON 数组请求体；Excel 列与行对象字段按字段声明顺序对应（顺序可用 @BeanField 调整）。
 * <p>各属性提供解析控制：param 指定请求中的文件参数名（缺省自动探测）、ignoreRows 跳过表头行、sheet 选择工作表下标；
 * 列绑定与顺序由行对象字段的 {@link ExcelField} 声明（name 表头名 &gt; index 列索引 &gt; order 顺序）。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.PARAMETER)
@Documented
public @interface Excel {
    /**
     * 请求参数名
     * 默认为空，自动读取方法参数名作为请求参数名 或 有且只有一个文件时，自动绑定
     * @return
     */
    String param() default "";

    /**
     * 忽略前几行,从1开始计数(默认0全读)
     */
    int ignoreRows() default 0;

    /**
     * 处理指定下标的sheet页
     * @return
     */
    int sheet() default 0;

    /**
     * 日期列时区重锚（墙钟口径）：缺省空 = 兼容现状（不做重锚，按 JVM 默认时区处理）；
     * 非空时对 Excel 日期列做"取墙钟、按目标区重建"变换——SAX 读取器给出的 Date 是
     * JVM 时区口径，本参数按 ZoneId 合法名（如 "UTC"、"Asia/Shanghai"）把同一墙钟
     * 时刻重锚到目标区（如 timezone="UTC" 时本地 2026-01-01 零点 → 2026-01-01T00:00Z，
     * 与 exceljs 同口径）。影响 Date→String（{@link #datePattern}）与 Date→Long 两条转换。
     */
    String timezone() default "";

    /**
     * Date→String 输出格式：缺省空 = 兼容现状（yyyy-MM-dd HH:mm:ss，本地区）；
     * 非空时按本 pattern 格式化（hutool DateUtil 格式语法，如 "yyyy-MM-dd" 可输出不带
     * 零点时分秒的纯日期串），且格式化时区遵循 {@link #timezone}。
     */
    String datePattern() default "";

    /**
     * 上传文件大小上限（声明式上传防护，可选）：缺省空 = 不校验（兼容现状）。
     * 支持 Spring DataSize 语法（"5MB" / "512KB" / 纯数字按字节），超限在**解析前**抛
     * ExcelException。与容器 spring.servlet.multipart.max-file-size 配平：容器上限兜底，
     * 本参数按业务收紧。
     */
    String maxSize() default "";

    /**
     * 允许的文件扩展名（声明式上传防护，可选）：缺省空数组 = 不校验（兼容现状）。
     * 小写、不带点（如 {"xlsx","xls"}，忽略大小写）；配置后同时按 ExcelUploadGuard 的默认
     * MIME 白名单校验。maxSize 与 accept 任一非空即启用三层校验（扩展名 / MIME / 大小），
     * 均先于解析执行。
     */
    String[] accept() default {};

    /**
     * 空行处理策略（可选，默认 {@link EmptyRows#TRIM_TRAILING}）："空行"指文件里存在但没有
     * 数据值的行（仅格式的空白行也算；文件里根本不存在的行不合成）。
     * <ul>
     *   <li>{@link EmptyRows#TRIM_TRAILING}：去掉最后一个有数据的行之后的空行，中间空行保留（默认）；</li>
     *   <li>{@link EmptyRows#DROP_ALL}：去掉所有空行；</li>
     *   <li>{@link EmptyRows#KEEP_ALL}：全部保留。</li>
     * </ul>
     */
    EmptyRows emptyRows() default EmptyRows.TRIM_TRAILING;

    /**
     * 表头行下标（0 基视觉行号，默认首行）：仅当行对象存在 {@code @ExcelField(name)} 字段时生效——
     * 指定以哪一行作为表头行做名字匹配（多行表头时设为实际列名所在行，如第二行为列名则 headerIndex=1）。
     * name 模式下数据行起点 = max(headerIndex+1, ignoreRows)；无 name 字段时本参数不参与
     * （数据起点仍为 ignoreRows，行为与之前一致）。
     */
    int headerIndex() default 0;
}
