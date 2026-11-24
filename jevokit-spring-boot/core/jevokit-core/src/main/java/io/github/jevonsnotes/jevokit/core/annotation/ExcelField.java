package io.github.jevonsnotes.jevokit.core.annotation;

import java.lang.annotation.*;

/**
 * Excel 行对象字段声明：列绑定方式与字段排序（替代 {@link BeanField}，同字段两注解并存时本注解优先）。
 * <p>绑定优先级：{@link #name()}（表头名）&gt; {@link #index()}（列索引）&gt; {@link #order()}（顺序）。
 * <ul>
 *   <li>{@link #name()}：与表头行（{@code @Excel(headerIndex)} 指定，默认首行）文本 trim 后精确匹配；
 *       匹配不到、表头重复均直接报错（fail-fast）；仅 multipart 上传生效（JSON 按键名绑定）。</li>
 *   <li>{@link #index()}：0 基列索引直绑（首列为 0）——注意与 {@code ExcelException#getColumnIndex()}
 *       的 1 基 Excel 视觉列号口径不同。</li>
 *   <li>{@link #order()}：顺序匹配——按 order 升序依次绑定未被 name/index 字段占用的列；
 *       全部字段都未配置 name/index 时保持旧语义（字段序 = 列序 1:1）。</li>
 * </ul>
 */
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface ExcelField {

    /**
     * 表头名匹配（最高优先级）：与表头行文本 trim 后精确匹配；空 = 不按名匹配。
     */
    String name() default "";

    /**
     * 列索引匹配（次优先级）：0 基（首列为 0）；负数 = 不按索引匹配。
     */
    int index() default -1;

    /**
     * 顺序匹配（最低优先级）：order 升序；未配置排最末（与无注解字段一致）。
     */
    int order() default Integer.MAX_VALUE;
}
