package io.github.jevonsnotes.jevokit.excel.util;

import io.github.jevonsnotes.jevokit.core.exception.ExcelException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockPart;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ExcelUploadGuard 三层防护用例：扩展名 / MIME / 大小。
 */
class ExcelUploadGuardTest {

    private MockPart part(String fileName, String contentType, int size) {
        byte[] content = new byte[size];
        java.util.Arrays.fill(content, (byte) 0x41);
        MockPart part = new MockPart("file", fileName, content);
        if (contentType != null) {
            part.getHeaders().setContentType(org.springframework.http.MediaType.parseMediaType(contentType));
        }
        return part;
    }

    @Test
    @DisplayName("合法 xlsx（标准 MIME、扩展名白名单内、大小内）：放行")
    void validXlsxPasses() {
        MockPart part = part("报表.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", 1024);
        assertThatCode(() -> ExcelUploadGuard.guard(part, 1024 * 1024, "xlsx", "xls"))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("扩展名不在白名单：拒绝")
    void badExtensionRejected() {
        MockPart part = part("evil.exe", "application/octet-stream", 16);
        assertThatThrownBy(() -> ExcelUploadGuard.guard(part, 1024 * 1024, "xlsx"))
                .isInstanceOf(ExcelException.class)
                .hasMessageContaining("扩展名");
    }

    @Test
    @DisplayName("扩展名大小写不敏感：XLSX 放行")
    void extensionCaseInsensitive() {
        MockPart part = part("REPORT.XLSX",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", 16);
        assertThatCode(() -> ExcelUploadGuard.guard(part, 1024 * 1024, "xlsx"))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("MIME 白名单外：拒绝")
    void badMimeRejected() {
        MockPart part = part("report.xlsx", "text/html", 16);
        assertThatThrownBy(() -> ExcelUploadGuard.guard(part, 1024 * 1024, "xlsx"))
                .isInstanceOf(ExcelException.class)
                .hasMessageContaining("文件类型");
    }

    @Test
    @DisplayName("超出大小上限：拒绝；≤0 表示不限制")
    void sizeLimit() {
        MockPart part = part("report.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", 2048);
        assertThatThrownBy(() -> ExcelUploadGuard.guard(part, 1024, "xlsx"))
                .isInstanceOf(ExcelException.class)
                .hasMessageContaining("大小上限");
        assertThatCode(() -> ExcelUploadGuard.guard(part, 0, "xlsx")).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("空扩展名列表与空 MIME 列表：对应维度不校验（仅校验大小）")
    void emptyWhitelistSkipsDimensionCheck() {
        MockPart part = new MockPart("file", "noext", "data".getBytes(StandardCharsets.UTF_8));
        assertThatCode(() -> ExcelUploadGuard.guard(part, 1024 * 1024, new String[0]))
                .doesNotThrowAnyException();
    }
}
