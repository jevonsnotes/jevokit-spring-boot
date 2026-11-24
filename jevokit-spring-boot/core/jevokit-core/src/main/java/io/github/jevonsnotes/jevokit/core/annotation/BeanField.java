package io.github.jevonsnotes.jevokit.core.annotation;

import java.lang.annotation.*;

/**
 * 标注字段顺序。
 * @deprecated 由 {@link ExcelField} 取代（支持表头名/列索引绑定与顺序）；本注解保留一版兼容存量使用，
 * 两个注解同时识别（同字段并存时 {@link ExcelField} 优先），下一个破坏性版本（3.5.4.x / 2.7.4.x）移除。
 */
@Deprecated
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface BeanField {
    /**
     * 顺序优先级，值越小越靠前
     * @return
     */
    int order();
}
