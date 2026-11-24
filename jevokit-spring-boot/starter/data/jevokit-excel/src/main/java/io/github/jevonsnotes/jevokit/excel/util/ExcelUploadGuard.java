package io.github.jevonsnotes.jevokit.excel.util;

import cn.hutool.core.util.StrUtil;
import io.github.jevonsnotes.jevokit.core.exception.ExcelException;
import jakarta.servlet.http.Part;

import java.util.Arrays;
import java.util.Locale;

/**
 * Excel 上传防护（三层：扩展名 / MIME / 大小）。两条使用路径：
 * <ol>
 *   <li><b>声明式（推荐）</b>：{@code @Excel(maxSize = "5MB", accept = {"xlsx"})}——由
 *       ExcelResolver 在解析前自动调用本类，业务代码零改动；默认不配置即不校验（行为不变）。</li>
 *   <li><b>显式调用</b>：非 {@code @Excel} 流程（自写解析）或需要自定义 MIME 白名单时直接调用。
 *       注意 {@code @Excel} 的解析发生在参数解析器里、早于 Controller 方法体——该流程请在注解里
 *       配置（声明式），或在更靠前的 HandlerInterceptor/Filter 中调用。</li>
 * </ol>
 *
 * <p>用法：
 * <pre>{@code
 * ExcelUploadGuard.guard(part, 5L * 1024 * 1024, "xlsx", "xls");
 * }</pre>
 * 扩展名按文件名后缀（忽略大小写）校验；MIME 按 part 的 Content-Type 校验（浏览器/网关提供的
 * 客户端可控头，仅作低成本防线，不作为安全边界）；大小按 part 实际字节数（容器解析后，
 * 与 {@code spring.servlet.multipart.max-file-size} 配平使用）。zip 炸弹防护依赖 POI 内置
 * {@code ZipSecureFile} 默认阈值（0.01），XSSF 解析路径天然生效。
 *
 * <p>安全边界说明：本类防的是误传/低成本的恶意上传；真正的业务级防线（病毒扫描、内容校验、
 * 列结构校验）由业务层负责。JAX/JSON 请求体形态（非 multipart）不适用本类。
 */
public final class ExcelUploadGuard {

    /** Excel 常用 MIME（含通用二进制回退：部分浏览器对 xlsx 给 application/octet-stream）。 */
    private static final String[] DEFAULT_MIME = {
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.ms-excel",
            "application/octet-stream"
    };

    private ExcelUploadGuard() {
    }

    /**
     * 三层防护（扩展名 / MIME / 大小），任一不通过抛 {@link ExcelException}（消息面向使用方）。
     *
     * @param part          multipart 文件 part
     * @param maxSizeBytes  大小上限（字节；≤0 表示不限制）
     * @param allowedExts   允许的扩展名（小写、不带点，如 "xlsx","xls"；空 = 不校验扩展名）
     * @throws ExcelException 校验不通过
     */
    public static void guard(Part part, long maxSizeBytes, String... allowedExts) {
        guard(part, maxSizeBytes, DEFAULT_MIME, allowedExts);
    }

    /**
     * 同 {@link #guard(Part, long, String...)}，可自定义 MIME 白名单。
     *
     * @param allowedMimes 允许的 MIME（空 = 不校验 MIME）
     */
    public static void guard(Part part, long maxSizeBytes, String[] allowedMimes, String... allowedExts) {
        if (part == null) {
            throw new ExcelException("上传文件不能为空");
        }
        String fileName = part.getSubmittedFileName();
        // 扩展名
        if (allowedExts != null && allowedExts.length > 0) {
            String ext = StrUtil.subAfter(StrUtil.nullToEmpty(fileName), ".", true)
                    .toLowerCase(Locale.ROOT);
            boolean hit = Arrays.stream(allowedExts)
                    .anyMatch(a -> a != null && a.trim().toLowerCase(Locale.ROOT).equals(ext));
            if (!hit) {
                throw new ExcelException("不支持的文件扩展名：" + (StrUtil.isBlank(ext) ? "(无)" : ext)
                        + "，允许：" + Arrays.toString(allowedExts));
            }
        }
        // MIME（客户端可控头，低成本防线）
        if (allowedMimes != null && allowedMimes.length > 0) {
            String mime = StrUtil.nullToEmpty(part.getContentType()).toLowerCase(Locale.ROOT);
            boolean hit = mime.isEmpty() || Arrays.stream(allowedMimes)
                    .anyMatch(m -> m != null && m.toLowerCase(Locale.ROOT).equals(mime));
            if (!hit) {
                throw new ExcelException("不支持的文件类型：" + mime + "，允许：" + Arrays.toString(allowedMimes));
            }
        }
        // 大小（容器解析后的实际字节数）
        if (maxSizeBytes > 0 && part.getSize() > maxSizeBytes) {
            throw new ExcelException("文件超出大小上限（" + maxSizeBytes + " 字节，实际 " + part.getSize() + "）");
        }
    }
}
