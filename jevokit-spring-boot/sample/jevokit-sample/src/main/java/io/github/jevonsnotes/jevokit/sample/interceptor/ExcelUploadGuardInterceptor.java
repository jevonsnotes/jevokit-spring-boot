package io.github.jevonsnotes.jevokit.sample.interceptor;

import io.github.jevonsnotes.jevokit.excel.util.ExcelUploadGuard;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.Part;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Collection;

 /**
 * ExcelUploadGuard 用法演示：扩展名 / MIME / 大小三层上传防护（规则：单文件 ≤ 5MB、仅 xlsx）。
 *
 * <p><b>为什么要放在拦截器而不是 Controller 方法里</b>：{@code @Excel List<T>} 的解析发生在
 * 参数解析器（ExcelResolver），早于 Controller 方法体——方法里再调 guard 已经晚了（文件已解析完，
 * 防护失去意义）。要在解析前拒绝，必须挂在更靠前的环节：HandlerInterceptor.preHandle 或 Filter。
 * 本演示只挂到 /excel/importExcelGuarded（见 ExcelUploadGuardConfiguration），其余端点不受影响。
 *
 * <p>guard 不通过抛 ExcelException，由 ExcelApi 的 @ExceptionHandler 转成统一错误响应。
 */
public class ExcelUploadGuardInterceptor implements HandlerInterceptor {

    /** 演示规则：单文件上限 5MB（与 spring.servlet.multipart.max-file-size=20MB 配平：容器上限兜底，业务上限收紧）。 */
    private static final long MAX_SIZE = 5L * 1024 * 1024;
    /** 演示规则：允许的扩展名（小写、不带点）。 */
    private static final String[] ACCEPT = {"xlsx"};

    /**
     * 解析前校验：仅处理 multipart 请求，只检查文件 part（有文件名的），普通表单字段跳过。
     * @param request 当前请求
     * @param response 当前响应
     * @param handler 目标处理器
     * @return 恒 true（不通过时直接抛异常，不进入解析）
     * @throws Exception 取 part 失败（含容器级超限 MaxUploadSizeExceededException）
     */
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        String contentType = request.getContentType();
        if (contentType != null && contentType.startsWith(MediaType.MULTIPART_FORM_DATA_VALUE)) {
            Collection<Part> parts = request.getParts();
            for (Part part : parts) {
                if (part.getSubmittedFileName() != null) {
                    // 只知道 part 名时可直接 request.getPart("file1")；这里遍历文件 part，规则对请求内全部文件生效
                    ExcelUploadGuard.guard(part, MAX_SIZE, ACCEPT);
                }
            }
        }
        return true;
    }
}
