package io.github.jevonsnotes.jevokit.sample.e2e;

import cn.hutool.core.io.IoUtil;
import cn.hutool.core.io.resource.ResourceUtil;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockPart;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultHandlers;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import io.github.jevonsnotes.jevokit.sample.JevokitSampleApplication;

import java.io.ByteArrayOutputStream;
import java.net.URL;

import static org.hamcrest.Matchers.containsString;

/**
 * excel 模块 E2E（原 MockTest.testExcel 拆分）。
 *
 * <p>默认测试集（无需 MQ）：内建 @ActiveProfiles("local") 排除 RocketMQ 自动装配，环境仅需 Redis 在位 + H2 内存自给。
 * 用 main resources 里的模板样例文件走 multipart 导入链路。
 *
 * <p>上传防护用例（importExcelGuarded）验证 ExcelUploadGuard 在 @Excel 解析之前的拦截：
 * 合法 xlsx 放行；扩展名 / MIME / 大小不合规在解析前返回 status=-1。
 */
@Slf4j
@ActiveProfiles("local")
@DisplayName("excel 端到端")
@SpringBootTest(classes = JevokitSampleApplication.class)
@AutoConfigureMockMvc
class ExcelE2ETest {

    private static final String XLSX_MIME =
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    @Autowired
    MockMvc mockMvc;

    /** 模板样例文件字节（src/main/resources/tpl/excel/importExcel.xlsx）。 */
    private byte[] templateBytes() throws Exception {
        URL resource = ResourceUtil.getResource("tpl/excel/importExcel.xlsx");
        return IoUtil.readBytes(resource.openStream());
    }

    private MockPart part(String partName, String fileName, byte[] content, String contentType) {
        MockPart part = new MockPart(partName, fileName, content);
        if (contentType != null) {
            part.getHeaders().setContentType(MediaType.parseMediaType(contentType));
        }
        return part;
    }

    @Test
    @DisplayName("multipart 导入 importExcel.xlsx：解析成功返回 status=0")
    void excelImportParsesTemplate() throws Exception {
        MockPart part = part("file1", "importExcel.xlsx", templateBytes(), XLSX_MIME);

        // when / then
        String content = mockMvc.perform(MockMvcRequestBuilders
                        .multipart("/excel/importExcel")
                        .part(part)
                        .contentType(MediaType.MULTIPART_FORM_DATA_VALUE))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.status").value(0))
                .andDo(MockMvcResultHandlers.print())
                .andReturn()
                .getResponse()
                .getContentAsString();
        log.info("excel import response {}", content);
    }

    @Test
    @DisplayName("ExcelRow 形态：返回真实行号（首条数据为第 2 行，表头占第 1 行）")
    void importWithRowNumber() throws Exception {
        mockMvc.perform(MockMvcRequestBuilders
                        .multipart("/excel/importExcelWithRowNum")
                        .part(part("file1", "importExcel.xlsx", templateBytes(), XLSX_MIME))
                        .contentType(MediaType.MULTIPART_FORM_DATA_VALUE))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.status").value(0))
                .andExpect(MockMvcResultMatchers.jsonPath("$.data", containsString("firstRow=2")));
    }

    @Test
    @DisplayName("@Valid 校验真正生效：缺少必填列（date）→ status=-1，消息含数据校验不通过")
    void validAnnotationRejectsMissingRequiredColumn() throws Exception {
        byte[] xlsx;
        try (XSSFWorkbook wb = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("sheet0");
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("pkey");
            header.createCell(1).setCellValue("handlerCode");
            header.createCell(2).setCellValue("policyNo");
            header.createCell(3).setCellValue("date");
            Row row = sheet.createRow(1);
            row.createCell(0).setCellValue(1);
            row.createCell(1).setCellValue("H1");
            row.createCell(2).setCellValue("P1");   // date 列缺失（@NotNull）
            wb.write(out);
            xlsx = out.toByteArray();
        }
        mockMvc.perform(MockMvcRequestBuilders
                        .multipart("/excel/importExcel")
                        .part(part("file1", "missing-date.xlsx", xlsx, XLSX_MIME))
                        .contentType(MediaType.MULTIPART_FORM_DATA_VALUE))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.status").value(-1))
                .andExpect(MockMvcResultMatchers.jsonPath("$.message", containsString("数据校验不通过")));
    }

    @Test
    @DisplayName("表头名匹配：headerIndex=1 多行表头，按 @ExcelField(name) 绑定（与声明顺序无关）")
    void importExcelByNameParsesHeaderRow() throws Exception {
        byte[] xlsx;
        try (XSSFWorkbook wb = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("sheet0");
            Row group = sheet.createRow(0);            // 第一行：分组标题
            group.createCell(0).setCellValue("基础信息");
            group.createCell(1).setCellValue("基础信息");
            group.createCell(2).setCellValue("基础信息");
            Row header = sheet.createRow(1);           // 第二行：列名（headerIndex=1）
            header.createCell(0).setCellValue("pkey");
            header.createCell(1).setCellValue("handlerCode");
            header.createCell(2).setCellValue("policyNo");
            Row data = sheet.createRow(2);
            data.createCell(0).setCellValue(1);
            data.createCell(1).setCellValue("H1");
            data.createCell(2).setCellValue("P1");
            wb.write(out);
            xlsx = out.toByteArray();
        }
        mockMvc.perform(MockMvcRequestBuilders
                        .multipart("/excel/importExcelByName")
                        .part(part("file1", "byname.xlsx", xlsx, XLSX_MIME))
                        .contentType(MediaType.MULTIPART_FORM_DATA_VALUE))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.status").value(0))
                .andExpect(MockMvcResultMatchers.jsonPath("$.data", containsString("rows=1")))
                .andExpect(MockMvcResultMatchers.jsonPath("$.data", containsString("firstRow=3")))
                .andExpect(MockMvcResultMatchers.jsonPath("$.data", containsString("pkey=1")));
    }

    @Test
    @DisplayName("未配置防护的端点（importExcel）：扩展名/MIME 不限，默认行为不变")
    void unguardedImportKeepsDefaultBehavior() throws Exception {
        mockMvc.perform(MockMvcRequestBuilders
                        .multipart("/excel/importExcel")
                        .part(part("file1", "importExcel.txt", templateBytes(), "text/plain"))
                        .contentType(MediaType.MULTIPART_FORM_DATA_VALUE))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.status").value(0));
    }

    @Test
    @DisplayName("上传防护：合法 xlsx（≤5MB）放行，@Excel 正常解析")
    void guardedImportAcceptsXlsx() throws Exception {
        mockMvc.perform(MockMvcRequestBuilders
                        .multipart("/excel/importExcelGuarded")
                        .part(part("file1", "importExcel.xlsx", templateBytes(), XLSX_MIME))
                        .contentType(MediaType.MULTIPART_FORM_DATA_VALUE))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.status").value(0))
                .andExpect(MockMvcResultMatchers.jsonPath("$.data", containsString("rows=")));
    }

    @Test
    @DisplayName("上传防护：扩展名不在白名单 → 解析前拒绝（内容本身是合法 xlsx，证明先于解析）")
    void guardedImportRejectsWrongExtension() throws Exception {
        mockMvc.perform(MockMvcRequestBuilders
                        .multipart("/excel/importExcelGuarded")
                        .part(part("file1", "importExcel.txt", templateBytes(), XLSX_MIME))
                        .contentType(MediaType.MULTIPART_FORM_DATA_VALUE))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.status").value(-1))
                .andExpect(MockMvcResultMatchers.jsonPath("$.message", containsString("扩展名")));
    }

    @Test
    @DisplayName("上传防护：MIME 白名单外（text/html）→ 拒绝")
    void guardedImportRejectsWrongMime() throws Exception {
        mockMvc.perform(MockMvcRequestBuilders
                        .multipart("/excel/importExcelGuarded")
                        .part(part("file1", "importExcel.xlsx", templateBytes(), "text/html"))
                        .contentType(MediaType.MULTIPART_FORM_DATA_VALUE))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.status").value(-1))
                .andExpect(MockMvcResultMatchers.jsonPath("$.message", containsString("文件类型")));
    }

    @Test
    @DisplayName("上传防护：超出 5MB → 拒绝（大小校验先于解析）")
    void guardedImportRejectsOversize() throws Exception {
        byte[] oversize = new byte[5 * 1024 * 1024 + 1];
        mockMvc.perform(MockMvcRequestBuilders
                        .multipart("/excel/importExcelGuarded")
                        .part(part("file1", "big.xlsx", oversize, XLSX_MIME))
                        .contentType(MediaType.MULTIPART_FORM_DATA_VALUE))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.status").value(-1))
                .andExpect(MockMvcResultMatchers.jsonPath("$.message", containsString("大小上限")));
    }
}
