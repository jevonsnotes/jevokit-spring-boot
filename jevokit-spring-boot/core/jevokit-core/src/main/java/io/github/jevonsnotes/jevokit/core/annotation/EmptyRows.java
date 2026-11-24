package io.github.jevonsnotes.jevokit.core.annotation;

/**
 * 空行处理策略（{@link Excel#emptyRows()}）。"空行"指文件里存在但没有数据值的行
 * （仅格式的空白行也算；文件里根本不存在的行不合成）。
 */
public enum EmptyRows {

    /**
     * 默认：去掉最后一个有数据的行**之后**的空行；中间的空行保留（行号不丢）。
     */
    TRIM_TRAILING,

    /**
     * 去掉所有空行（中间的与末尾的都不保留）。
     */
    DROP_ALL,

    /**
     * 全部保留（末尾空行也保留，会得到全字段为 null 的行对象）。
     */
    KEEP_ALL
}
