package io.github.jevonsnotes.jevokit.excel.resolver;

import cn.hutool.core.io.FileUtil;
import io.github.jevonsnotes.jevokit.core.annotation.Excel;
import io.github.jevonsnotes.jevokit.core.exception.ExcelException;
import io.github.jevonsnotes.jevokit.core.annotation.BeanField;
import io.github.jevonsnotes.jevokit.core.annotation.EmptyRows;
import io.github.jevonsnotes.jevokit.core.annotation.ExcelField;
import io.github.jevonsnotes.jevokit.excel.vo.ExcelRow;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.Part;
import org.apache.poi.common.usermodel.HyperlinkType;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFFormulaEvaluator;
import org.apache.poi.xssf.usermodel.XSSFRichTextString;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockPart;
import org.springframework.web.context.request.ServletWebRequest;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Month;
import java.time.ZonedDateTime;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ExcelResolver 语义基线测试（7 分支零行为差异用例）：
 * Date 列/公式取缓存/富文本拼接/超链接取文本/空值不置键/区间行/数值最短字面量，
 * 外加 timezone 墙钟重锚、datePattern、行级异常定位、Boolean/枚举/String trim。
 *
 * <p>用 POI 写 xlsx（含公式缓存值/富文本/超链接/空白单元格的构造性场景），
 * 经 MockPart + ServletWebRequest 直调 {@link ExcelResolver#resolveArgument}。
 */
class ExcelResolverSemanticsTest {

    private final ExcelResolver resolver = new ExcelResolver();
    private File tempFile;

    @AfterEach
    void cleanup() {
        if (tempFile != null) {
            FileUtil.del(tempFile);
            tempFile = null;
        }
    }

    // ───────────────── 行对象类型（字段声明顺序即列序） ─────────────────

    /** 数值/文本/日期混合行（含 Boolean/枚举/BigDecimal）。 */
    public static class Row1 {
        private String text;            // 0 文本（trim 断言）
        private Integer count;          // 1 数字列 × Integer（原必炸组合回归）
        private Long bigValue;          // 2 数字列 × Long
        private BigDecimal amount;      // 3 最短字面量
        private Boolean enabled;        // 4 Boolean（文本 true/false）
        private Color color;            // 5 枚举
        private Date created;           // 6 日期

        public enum Color { RED, GREEN, BLUE }
    }

    /** 日期列三种目标字段（String datePattern/Long）。 */
    public static class DateRow {
        private String dateText;        // 0：datePattern 输出
        private Long epoch;             // 1：重锚后毫秒
    }

    /** 仅两个字段（空值/区间行用）。 */
    public static class SimpleRow {
        private String col1;
        private String col2;
    }

    /** JSON 绑定行（带 getter/setter）。 */
    public static class JsonRow {
        private String col1;
        private String col2;

        public String getCol1() { return col1; }
        public void setCol1(String col1) { this.col1 = col1; }
        public String getCol2() { return col2; }
        public void setCol2(String col2) { this.col2 = col2; }
    }

    /** 表头名匹配行（声明顺序与列序刻意打乱）。 */
    public static class NameRow {
        @ExcelField(name = "数量")
        private Integer count;
        @ExcelField(name = "名称")
        private String text;
        @ExcelField(name = "备注")
        private String remark;
    }

    /** 列索引匹配行（0 基）。 */
    public static class IndexRow {
        @ExcelField(index = 1)
        private Integer count;
        @ExcelField(index = 0)
        private String text;
    }

    /** 混用行：name + index + order 填空位。 */
    public static class MixedRow {
        @ExcelField(name = "数量")
        private Integer count;
        @ExcelField(index = 2)
        private String remark;
        @ExcelField(order = 1)
        private String text;
    }

    /** 表头匹配失败行。 */
    public static class MissingHeaderRow {
        @ExcelField(name = "不存在的列")
        private String x;
    }

    /** 重复表头行。 */
    public static class DuplicateHeaderRow {
        @ExcelField(name = "金额")
        private String a;
    }

    /** name+index 同配行。 */
    public static class BothRow {
        @ExcelField(name = "数量", index = 0)
        private Integer count;
    }

    /** 旧注解回归行（@BeanField 仍生效）。 */
    public static class LegacyRow {
        @BeanField(order = 2)
        private String col2;
        @BeanField(order = 1)
        private String col1;
    }

    /** 单个 Date 字段（Date→Date 重锚主场景）。 */
    public static class DateOnlyRow {
        private Date day;
    }

    /** 基本类型字段（int/double/boolean）与 Boolean→String。 */
    public static class PrimitiveRow {
        private int id;          // 0 数值列 → int
        private double ratio;    // 1 数值列 → double
        private boolean active;  // 2 Boolean cell → boolean
        private String flagText; // 3 Boolean cell → String
    }

    // ───────────────── Controller 方法桩（供 MethodParameter 构造） ─────────────────

    static class ControllerStub {
        public void m1(@Excel List<Row1> rows) { }
        public void m2(@Excel(timezone = "UTC", datePattern = "yyyy-MM-dd") List<DateRow> rows) { }
        public void m3(@Excel(ignoreRows = 1) List<SimpleRow> rows) { }
        public void m4(@Excel List<SimpleRow> rows) { }
        public void m5(@Excel @jakarta.validation.Valid List<SimpleRow> rows) { }
        public void m6(@Excel List<PrimitiveRow> rows) { }
        public void m7(@Excel(ignoreRows = 1) List<Row1> rows) { }
        public void m8(@Excel(maxSize = "1KB") List<SimpleRow> rows) { }
        public void m9(@Excel(accept = "xlsx") List<SimpleRow> rows) { }
        public void m10(@Excel(maxSize = "oops") List<SimpleRow> rows) { }
        public void m11(@Excel(timezone = "UTC", datePattern = "yyyy-MM-dd") List<DateOnlyRow> rows) { }
        public void m12(@Excel List<DateOnlyRow> rows) { }
        public void m13(@Excel(emptyRows = EmptyRows.DROP_ALL) List<SimpleRow> rows) { }
        public void m14(@Excel(emptyRows = EmptyRows.KEEP_ALL) List<SimpleRow> rows) { }
        public void m15(@Excel(ignoreRows = 1) List<ExcelRow<SimpleRow>> rows) { }
        public void m16(@Excel(ignoreRows = 1) @jakarta.validation.Valid List<ExcelRow<SimpleRow>> rows) { }
        @SuppressWarnings("rawtypes")
        public void m17(@Excel List rows) { }                    // 原始类型：没写泛型
        public void m18(@Excel List<?> rows) { }                 // 通配符
        @SuppressWarnings("rawtypes")
        public void m19(@Excel List<ExcelRow> rows) { }          // ExcelRow 未带业务对象泛型
        public void m20(@Excel List<Runnable> rows) { }          // 行类型不可实例化（接口）
        public void m21(@Excel List<ExcelRow<Map<String, Object>>> rows) { }   // 内层为 Map
        public void m22(@Excel List<Map<String, Object>> rows) { }             // 行类型为 Map（非 ExcelRow）
        @SuppressWarnings("rawtypes")
        public void m23(@Excel List<ExcelRow<List>> rows) { }                   // 内层为原始 List
        public void m35(@Excel List<JsonRow> rows) { }
        public void m27(@Excel List<NameRow> rows) { }
        public void m28(@Excel(headerIndex = 1) List<NameRow> rows) { }
        public void m29(@Excel(ignoreRows = 1) List<IndexRow> rows) { }
        public void m30(@Excel(ignoreRows = 1) List<MixedRow> rows) { }
        public void m31(@Excel List<MissingHeaderRow> rows) { }
        public void m32(@Excel List<DuplicateHeaderRow> rows) { }
        public void m33(@Excel List<BothRow> rows) { }
    }

    /** 仅有带参构造器的行类型。 */
    public static class NoCtorRow {
        private String col;
        public NoCtorRow(String col) { this.col = col; }
    }

    /** 抽象行类型。 */
    public abstract static class AbstractRow {
        private String col;
    }

    static class CtorStub {
        @SuppressWarnings("rawtypes")
        public void m24(@Excel List<AbstractRow> rows) { }
        public void m25(@Excel List<NoCtorRow> rows) { }
        public void m26(@Excel List rows) { }
        public void m34(@Excel(ignoreRows = 1) List<LegacyRow> rows) { }
    }

    // ───────────────── xlsx 构造器 ─────────────────

    /** 写 xlsx 并落临时文件（workbook 操作通过回调完成，自动评估公式缓存）。 */
    private File writeWorkbook(Consumer<XSSFWorkbook> writer) throws Exception {
        try (XSSFWorkbook workbook = new XSSFWorkbook()) {
            Sheet sheet = workbook.createSheet("sheet0");
            writer.accept(workbook);
            XSSFFormulaEvaluator.evaluateAllFormulaCells(workbook);   // 公式缓存值落盘
            try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                workbook.write(out);
                tempFile = File.createTempFile("repro-", ".xlsx");
                FileUtil.writeBytes(out.toByteArray(), tempFile);
                return tempFile;
            }
        }
    }

    @FunctionalInterface
    interface Consumer<T> {
        void accept(T t) throws Exception;
    }

    /** 把任意工作簿字节落到当前临时文件（xls 等 XSSF 之外的格式）。 */
    private void writeBytes(byte[] bytes) throws Exception {
        if (tempFile != null) {
            FileUtil.del(tempFile);
        }
        tempFile = File.createTempFile("repro-", ".bin");
        FileUtil.writeBytes(bytes, tempFile);
    }

    /** 走 resolver：按桩方法名解析当前临时文件（无 Binding 工厂）。 */
    private List<?> resolve(String stubName) throws Exception {
        return resolveWithBinder(stubName, null);
    }

    /** 按方法名在两个桩类里找方法。 */
    private Method findStub(String stubName) {
        for (Class<?> stubClass : new Class<?>[]{ControllerStub.class, CtorStub.class}) {
            for (Method m : stubClass.getDeclaredMethods()) {
                if (m.getName().equals(stubName)) {
                    return m;
                }
            }
        }
        throw new IllegalStateException("桩方法不存在：" + stubName);
    }

    /** 走 resolver（JSON 请求体路径：按键名绑定，@ExcelField 不参与）。 */
    private List<?> resolveJson(String stubName, String json) throws Exception {
        Method method = findStub(stubName);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setMethod("POST");
        request.setContentType("application/json");
        request.setContent(json.getBytes(StandardCharsets.UTF_8));
        return (List<?>) resolver.resolveArgument(new MethodParameter(method, 0), null,
                new ServletWebRequest(request), null);
    }

    /** 走 resolver：可注入 WebDataBinderFactory（@Valid 校验用）。 */
    private List<?> resolveWithBinder(String stubName,
                                      org.springframework.web.bind.support.WebDataBinderFactory binderFactory) throws Exception {
        return resolveWithBinder(stubName, binderFactory, tempFile.getName());
    }

    /** 走 resolver：可指定上传文件名（声明式防护的扩展名校验用）。 */
    private List<?> resolveWithBinder(String stubName,
                                      org.springframework.web.bind.support.WebDataBinderFactory binderFactory,
                                      String fileName) throws Exception {
        Method method = findStub(stubName);
        MethodParameter parameter = new MethodParameter(method, 0);
        Excel excel = parameter.getParameterAnnotation(Excel.class);
        MockPart part = new MockPart("file", fileName, FileUtil.readBytes(tempFile));
        part.getHeaders().setContentType(new org.springframework.http.MediaType("application", "vnd.openxmlformats-officedocument.spreadsheetml.sheet"));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addPart(part);
        request.setMethod("POST");
        request.setContentType("multipart/form-data; boundary=x");
        ExcelResolver resolver = new ExcelResolver();
        return (List<?>) resolver.resolveArgument(
                parameter, null, new ServletWebRequest(request), binderFactory);
    }

    // ───────────────── 分支 1：Date 列（timezone 重锚 + datePattern + Long） ─────────────────

    @Test
    @DisplayName("Date 列：timezone=UTC 墙钟重锚 + datePattern 纯日期串 + Long 重锚毫秒")
    void dateColumnReanchorAndPattern() throws Exception {
        writeWorkbook(wb -> {
            Sheet sheet = wb.getSheetAt(0);
            Row row = sheet.createRow(0);
            // JVM 默认时区写死本地 2026-01-01 00:00:00 的 Date（墙钟口径，模拟 hutool SAX 产物）
            java.util.Calendar c = java.util.Calendar.getInstance();
            c.set(2026, java.util.Calendar.JANUARY, 1, 0, 0, 0);
            c.set(java.util.Calendar.MILLISECOND, 0);
            Date wallLocalMidnight = c.getTime();

            Cell dateCell = row.createCell(0);
            CellStyle dateStyle = wb.createCellStyle();
            dateStyle.setDataFormat(wb.createDataFormat().getFormat("yyyy-mm-dd hh:mm:ss"));
            dateCell.setCellValue(wallLocalMidnight);
            dateCell.setCellStyle(dateStyle);

            Cell epochCell = row.createCell(1);
            epochCell.setCellValue(wallLocalMidnight);
            epochCell.setCellStyle(dateStyle);
        });
        List<?> rows = resolve("m2");
        assertThat(rows).hasSize(1);
        DateRow row = (DateRow) rows.get(0);
        // 墙钟重锚：本地区 2026-01-01 00:00 → UTC 同墙钟 → 2026-01-01T00:00Z
        ZonedDateTime expected = LocalDateTime.of(2026, Month.JANUARY, 1, 0, 0)
                .atZone(java.time.ZoneId.of("UTC"));
        assertThat(row.dateText).as("datePattern 纯日期串").isEqualTo("2026-01-01");
        assertThat(row.epoch).as("重锚后毫秒（UTC 零点）").isEqualTo(expected.toInstant().toEpochMilli());
    }

    // ───────────────── 分支 2：公式取缓存值 ─────────────────

    @Test
    @DisplayName("公式列：SAX 取缓存计算值（非公式串），数字转 Integer 不再整单失败")
    void formulaUsesCachedValue() throws Exception {
        writeWorkbook(wb -> {
            Sheet sheet = wb.getSheetAt(0);
            Row row = sheet.createRow(0);
            Cell f = row.createCell(1);
            f.setCellFormula("1+1");
        });
        List<?> rows = resolve("m1");
        Row1 row = (Row1) rows.get(0);
        assertThat(row.count).as("公式缓存值 2 经 Integer exact 转换").isEqualTo(2);
    }

    // ───────────────── 分支 3：富文本拼接 ─────────────────

    @Test
    @DisplayName("富文本列：多段 RichTextString 取拼接后的完整文本")
    void richTextConcatenated() throws Exception {
        writeWorkbook(wb -> {
            Sheet sheet = wb.getSheetAt(0);
            Row row = sheet.createRow(0);
            XSSFRichTextString rich = new XSSFRichTextString("前段-");
            rich.append("中段", (org.apache.poi.xssf.usermodel.XSSFFont) null);
            rich.append("后段");
            row.createCell(0).setCellValue(rich);
        });
        List<?> rows = resolve("m1");
        Row1 row = (Row1) rows.get(0);
        assertThat(row.text).as("富文本拼接完整文本").isEqualTo("前段-中段后段");
    }

    // ───────────────── 分支 4：超链接取文本 ─────────────────

    @Test
    @DisplayName("超链接列：取单元格显示文本而非链接地址")
    void hyperlinkUsesDisplayText() throws Exception {
        writeWorkbook(wb -> {
            Sheet sheet = wb.getSheetAt(0);
            Row row = sheet.createRow(0);
            Cell cell = row.createCell(0);
            cell.setCellValue("点此跳转");
            Hyperlink link = wb.getCreationHelper().createHyperlink(HyperlinkType.URL);
            link.setAddress("https://example.com/doc");
            cell.setHyperlink(link);
        });
        List<?> rows = resolve("m1");
        Row1 row = (Row1) rows.get(0);
        assertThat(row.text).as("超链接取显示文本").isEqualTo("点此跳转");
    }

    // ───────────────── 分支 5：空值不置键 ─────────────────

    @Test
    @DisplayName("空白单元格：对象字段保持 null 不被置键")
    void blankCellLeavesFieldNull() throws Exception {
        writeWorkbook(wb -> {
            Sheet sheet = wb.getSheetAt(0);
            Row row = sheet.createRow(0);
            row.createCell(0).setCellValue("有值");
            // 列 1 留空（不创建 cell）
        });
        List<?> rows = resolve("m4");
        SimpleRow row = (SimpleRow) rows.get(0);
        assertThat(row.col1).isEqualTo("有值");
        assertThat(row.col2).as("空白单元格字段保持默认").isNull();
    }

    // ───────────────── 分支 6：区间行（ignoreRows 表头 + 末尾空行跳过） ─────────────────

    @Test
    @DisplayName("区间行：ignoreRows 跳表头，数据行逐行解析")
    void headerRowIgnored() throws Exception {
        writeWorkbook(wb -> {
            Sheet sheet = wb.getSheetAt(0);
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("列1标题");
            header.createCell(1).setCellValue("列2标题");
            Row data = sheet.createRow(1);
            data.createCell(0).setCellValue("v1");
            data.createCell(1).setCellValue("v2");
        });
        List<?> rows = resolve("m3");
        assertThat(rows).hasSize(1);
        SimpleRow row = (SimpleRow) rows.get(0);
        assertThat(row.col1).isEqualTo("v1");
        assertThat(row.col2).isEqualTo("v2");
    }

    // ───────────────── 分支 7：数值最短字面量 + 溢出保护 ─────────────────

    @Test
    @DisplayName("数值列：BigDecimal 最短字面量（123.0→123）+ Double→Integer exact + 溢出即拒")
    void numberShortestLiteralAndExact() throws Exception {
        writeWorkbook(wb -> {
            Sheet sheet = wb.getSheetAt(0);
            Row row = sheet.createRow(0);
            row.createCell(3).setCellValue(123.0);            // BigDecimal 最短字面量
            row.createCell(1).setCellValue(42.0);             // Double→Integer exact
        });
        List<?> rows = resolve("m1");
        Row1 row = (Row1) rows.get(0);
        assertThat(row.amount).as("最短字面量 123（非 123.0）").isEqualTo(new BigDecimal("123"));
        assertThat(row.count).as("Double→Integer exact").isEqualTo(42);

        // 溢出：2^31 超 Integer 上限 → exact 抛 → 整单 ExcelException（带定位）
        writeWorkbook(wb -> {
            Sheet sheet = wb.getSheetAt(0);
            Row row2 = sheet.createRow(0);
            row2.createCell(1).setCellValue(2_147_483_648.0);  // Integer.MAX + 1
        });
        assertThatThrownBy(() -> resolve("m1"))
                .isInstanceOf(ExcelException.class)
                .as("溢出即拒并带行级定位")
                .hasMessageContaining("行 1 列 2");
    }

    // ───────────────── 补充：Boolean/枚举/trim/异常定位 ─────────────────

    @Test
    @DisplayName("Boolean/枚举/String trim：常见转换补齐")
    void booleanEnumAndTrim() throws Exception {
        writeWorkbook(wb -> {
            Sheet sheet = wb.getSheetAt(0);
            Row row = sheet.createRow(0);
            Cell bool = row.createCell(4);
            bool.setCellValue(true);
            row.createCell(5).setCellValue("GREEN");
            Cell text = row.createCell(0);
            text.setCellValue("  前后有空格  ");
        });
        List<?> rows = resolve("m1");
        Row1 row = (Row1) rows.get(0);
        assertThat(row.enabled).isTrue();
        assertThat(row.color).as("String→枚举 valueOf").isEqualTo(Row1.Color.GREEN);
        assertThat(row.text).as("String 目标 trim").isEqualTo("前后有空格");
    }

    @Test
    @DisplayName("基本类型字段：数值列绑 int/double、Boolean cell 绑 boolean 与 String（不为 null 时的包装归一）")
    void primitiveFields() throws Exception {
        writeWorkbook(wb -> {
            Sheet sheet = wb.getSheetAt(0);
            Row row = sheet.createRow(0);
            row.createCell(0).setCellValue(5.0);
            row.createCell(1).setCellValue(1.5);
            row.createCell(2).setCellValue(true);
            row.createCell(3).setCellValue(false);
        });
        List<?> rows = resolve("m6");
        PrimitiveRow row = (PrimitiveRow) rows.get(0);
        assertThat(row.id).as("Double→int exact").isEqualTo(5);
        assertThat(row.ratio).as("Double→double").isEqualTo(1.5);
        assertThat(row.active).as("Boolean cell→boolean").isTrue();
        assertThat(row.flagText).as("Boolean cell→String").isEqualTo("false");
    }

    // ───────────────── 格式覆盖：xls（Excel 97-2003） ─────────────────

    @Test
    @DisplayName("xls（Excel 97-2003）仍可解析：文本/数值语义与 xlsx 一致（替换读取器前的既有能力，不可回退）")
    void legacyXlsStillParses() throws Exception {
        try (HSSFWorkbook wb = new HSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("sheet0");
            Row header = sheet.createRow(0);              // 表头：ignoreRows = 1 跳过
            header.createCell(0).setCellValue("text");
            header.createCell(1).setCellValue("count");
            Row row = sheet.createRow(1);
            row.createCell(0).setCellValue("  xls row  ");
            row.createCell(1).setCellValue(7);
            row.createCell(3).setCellValue(12.5);
            wb.write(out);
            writeBytes(out.toByteArray());
        }
        List<?> rows = resolve("m7");
        assertThat(rows).hasSize(1);
        Row1 row = (Row1) rows.get(0);
        assertThat(row.text).as("xls 文本列 trim").isEqualTo("xls row");
        assertThat(row.count).as("xls 数值列 → Integer").isEqualTo(7);
        assertThat(row.amount).as("xls 小数列 → BigDecimal 最短字面量").isEqualByComparingTo("12.5");
    }

    // ───────────────── Date→Date 重锚（提前返回短路回归） ─────────────────

    @Test
    @DisplayName("Date→Date：timezone 重锚对 Date 目标字段同样生效（此前被提前返回短路）")
    void dateReanchorAppliesToDateTarget() throws Exception {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.set(2026, java.util.Calendar.JANUARY, 1, 0, 0, 0);
        c.set(java.util.Calendar.MILLISECOND, 0);
        Date wallLocalMidnight = c.getTime();
        writeWorkbook(wb -> {
            Sheet sheet = wb.getSheetAt(0);
            Cell dateCell = sheet.createRow(0).createCell(0);
            CellStyle dateStyle = wb.createCellStyle();
            dateStyle.setDataFormat(wb.createDataFormat().getFormat("yyyy-mm-dd hh:mm:ss"));
            dateCell.setCellValue(wallLocalMidnight);
            dateCell.setCellStyle(dateStyle);
        });
        DateOnlyRow anchored = (DateOnlyRow) resolve("m11").get(0);
        ZonedDateTime expected = LocalDateTime.of(2026, Month.JANUARY, 1, 0, 0)
                .atZone(java.time.ZoneId.of("UTC"));
        assertThat(anchored.day.getTime()).as("重锚到 UTC 同一墙钟").isEqualTo(expected.toInstant().toEpochMilli());

        // 未配置 timezone：保持 JVM 时区口径（行为不变）
        writeWorkbook(wb -> {
            Sheet sheet = wb.getSheetAt(0);
            Cell dateCell = sheet.createRow(0).createCell(0);
            CellStyle dateStyle = wb.createCellStyle();
            dateStyle.setDataFormat(wb.createDataFormat().getFormat("yyyy-mm-dd hh:mm:ss"));
            dateCell.setCellValue(wallLocalMidnight);
            dateCell.setCellStyle(dateStyle);
        });
        DateOnlyRow plain = (DateOnlyRow) resolve("m12").get(0);
        assertThat(plain.day.getTime()).as("无 timezone 不重锚").isEqualTo(wallLocalMidnight.getTime());
    }

    // ───────────────── 空行策略 ─────────────────

    @Test
    @DisplayName("空行策略：默认 TRIM_TRAILING 去尾部空行保留中间空行；DROP_ALL 全去；KEEP_ALL 全留")
    void emptyRowsPolicies() throws Exception {
        writeWorkbook(wb -> {
            Sheet sheet = wb.getSheetAt(0);
            CellStyle style = wb.createCellStyle();
            sheet.createRow(0).createCell(0).setCellValue("a");
            sheet.createRow(1).createCell(0).setCellStyle(style);  // 中间空行（仅格式）
            sheet.createRow(2).createCell(0).setCellValue("b");
            sheet.createRow(3).createCell(0).setCellStyle(style);  // 尾部空行
            sheet.createRow(4).createCell(0).setCellStyle(style);  // 尾部空行
        });
        // 默认：中间空行保留（得到全空对象），尾部两行去掉 → 3 行
        List<?> defaults = resolve("m4");
        assertThat(defaults).hasSize(3);
        assertThat(((SimpleRow) defaults.get(1)).col1).as("中间空行保留（全空对象）").isNull();
        // DROP_ALL：中间与尾部空行都去掉 → 2 行
        List<?> dropAll = resolve("m13");
        assertThat(dropAll).hasSize(2);
        assertThat(((SimpleRow) dropAll.get(0)).col1).isEqualTo("a");
        assertThat(((SimpleRow) dropAll.get(1)).col1).isEqualTo("b");
        // KEEP_ALL：5 行
        assertThat(resolve("m14")).hasSize(5);
    }

    // ───────────────── ExcelRow：行号包装 ─────────────────

    @Test
    @DisplayName("List<ExcelRow<T>>：自动塞入 Excel 视觉行号（1 基，含 ignoreRows 跳过的表头）")
    void excelRowCarriesVisualRowNumber() throws Exception {
        writeWorkbook(wb -> {
            Sheet sheet = wb.getSheetAt(0);
            CellStyle style = wb.createCellStyle();
            sheet.createRow(0).createCell(0).setCellValue("header");
            sheet.createRow(1).createCell(0).setCellValue("v1");
            sheet.createRow(2).createCell(0).setCellStyle(style);  // 中间空行
            sheet.createRow(3).createCell(0).setCellValue("v2");
        });
        List<?> rows = resolve("m15");
        assertThat(rows).hasSize(3);
        ExcelRow<?> first = (ExcelRow<?>) rows.get(0);
        assertThat(first.getRowNum()).as("表头占第 1 行，首条数据为第 2 行").isEqualTo(2);
        assertThat(((SimpleRow) first.getData()).col1).isEqualTo("v1");
        ExcelRow<?> blank = (ExcelRow<?>) rows.get(1);
        assertThat(blank.getRowNum()).isEqualTo(3);
        assertThat(blank.getData()).as("空行也包行对象（全空）").isNotNull();
        assertThat(((SimpleRow) blank.getData()).col1).isNull();
        ExcelRow<?> last = (ExcelRow<?>) rows.get(2);
        assertThat(last.getRowNum()).isEqualTo(4);
    }

    @Test
    @DisplayName("ExcelRow + @Valid：校验内层业务对象，错误消息带 Excel 行号")
    void excelRowValidationUsesInnerObject() throws Exception {
        org.springframework.web.bind.support.WebBindingInitializer initializer = binder ->
                binder.setValidator(new org.springframework.validation.Validator() {
                    @Override
                    public boolean supports(Class<?> clazz) {
                        return true;
                    }

                    @Override
                    public void validate(Object target, org.springframework.validation.Errors errors) {
                        errors.reject("invalid", "测试校验失败");
                    }
                });
        org.springframework.web.bind.support.DefaultDataBinderFactory factory =
                new org.springframework.web.bind.support.DefaultDataBinderFactory(initializer);
        writeWorkbook(wb -> {
            Sheet sheet = wb.getSheetAt(0);
            sheet.createRow(0).createCell(0).setCellValue("header");
            sheet.createRow(1).createCell(0).setCellValue("v1");
        });
        assertThatThrownBy(() -> resolveWithBinder("m16", factory))
                .isInstanceOf(ExcelException.class)
                .as("错误消息带行号（首条数据为第 2 行）")
                .hasMessageContaining("行 2：");
    }

    // ───────────────── 泛型声明不规范 ─────────────────

    @Test
    @DisplayName("泛型缺失/不规范：原始 List、通配符、ExcelRow 未带泛型、不可实例化的行类型 → 明确报错，不静默")
    void malformedGenericsRejected() throws Exception {
        writeWorkbook(wb -> {
            Sheet sheet = wb.getSheetAt(0);
            Row row = sheet.createRow(0);
            row.createCell(0).setCellValue("v1");
            row.createCell(1).setCellValue("v2");
        });
        for (String stub : new String[]{"m17", "m18", "m19", "m20"}) {
            assertThatThrownBy(() -> resolve(stub))
                    .as(stub + " 应明确报错")
                    .isInstanceOf(ExcelException.class);
        }
        assertThatThrownBy(() -> resolve("m17")).as("原始 List")
                .hasMessageContaining("业务数据类型声明不规范");
        assertThatThrownBy(() -> resolve("m18")).as("通配符")
                .hasMessageContaining("业务数据类型声明不规范");
        assertThatThrownBy(() -> resolve("m19")).as("ExcelRow 未带泛型")
                .hasMessageContaining("ExcelRow");
        assertThatThrownBy(() -> resolve("m20")).as("接口类型不可实例化")
                .hasMessageContaining("无法实例化");
        assertThatThrownBy(() -> resolve("m21")).as("ExcelRow 内层为 Map")
                .isInstanceOf(ExcelException.class)
                .hasMessageContaining("内层类型需为具体业务类");
        assertThatThrownBy(() -> resolve("m22")).as("行类型为 Map")
                .hasMessageContaining("业务数据类型声明不规范");
    }

    @Test
    @DisplayName("行类型不可实例化：原始 List/抽象类/无无参构造器 → 声明期即报错（空文件也报，不等到有数据行）")
    void nonInstantiableRowTypesRejectedUpFront() throws Exception {
        writeWorkbook(wb -> { });                 // 空文件：没有任何数据行
        for (String stub : new String[]{"m23", "m24", "m25"}) {
            assertThatThrownBy(() -> resolve(stub))
                    .as(stub + " 空文件也应报声明错误")
                    .isInstanceOf(ExcelException.class);
        }
        assertThatThrownBy(() -> resolve("m23")).as("ExcelRow<List> 内层为集合")
                .hasMessageContaining("不支持集合/Map");
        assertThatThrownBy(() -> resolve("m24")).as("抽象类")
                .hasMessageContaining("无法实例化");
        assertThatThrownBy(() -> resolve("m25")).as("无无参构造器")
                .hasMessageContaining("无参构造器");
    }

    // ───────────────── 列绑定：@ExcelField name / index / order ─────────────────

    @Test
    @DisplayName("name 匹配：按表头名绑定，与字段声明顺序无关")
    void bindByName() throws Exception {
        writeWorkbook(wb -> {
            Sheet sheet = wb.getSheetAt(0);
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("名称");
            header.createCell(1).setCellValue("数量");
            header.createCell(2).setCellValue("备注");
            Row data = sheet.createRow(1);
            data.createCell(0).setCellValue("foo");
            data.createCell(1).setCellValue(7);
            data.createCell(2).setCellValue("note");
        });
        List<?> rows = resolve("m27");
        assertThat(rows).hasSize(1);
        NameRow row = (NameRow) rows.get(0);
        assertThat(row.count).as("表头[数量] → 第 2 列").isEqualTo(7);
        assertThat(row.text).as("表头[名称] → 第 1 列").isEqualTo("foo");
        assertThat(row.remark).as("表头[备注] → 第 3 列").isEqualTo("note");
    }

    @Test
    @DisplayName("多行表头：headerIndex=1 取第二行为表头，数据行从其后开始")
    void bindByMultiRowHeader() throws Exception {
        writeWorkbook(wb -> {
            Sheet sheet = wb.getSheetAt(0);
            Row group = sheet.createRow(0);
            group.createCell(0).setCellValue("基本信息");
            group.createCell(1).setCellValue("基本信息");
            group.createCell(2).setCellValue("其他");
            Row header = sheet.createRow(1);
            header.createCell(0).setCellValue("名称");
            header.createCell(1).setCellValue("数量");
            header.createCell(2).setCellValue("备注");
            Row data = sheet.createRow(2);
            data.createCell(0).setCellValue("foo");
            data.createCell(1).setCellValue(7);
        });
        List<?> rows = resolve("m28");
        assertThat(rows).as("数据行从第 3 行起（表头行不进数据）").hasSize(1);
        NameRow row = (NameRow) rows.get(0);
        assertThat(row.count).isEqualTo(7);
        assertThat(row.text).isEqualTo("foo");
    }

    @Test
    @DisplayName("index 匹配：0 基列索引直绑")
    void bindByIndex() throws Exception {
        writeWorkbook(wb -> {
            Sheet sheet = wb.getSheetAt(0);
            sheet.createRow(0).createCell(0).setCellValue("表头");
            Row data = sheet.createRow(1);
            data.createCell(0).setCellValue("foo");
            data.createCell(1).setCellValue(7);
        });
        List<?> rows = resolve("m29");
        IndexRow row = (IndexRow) rows.get(0);
        assertThat(row.text).as("index=0 → 第 1 列").isEqualTo("foo");
        assertThat(row.count).as("index=1 → 第 2 列").isEqualTo(7);
    }

    @Test
    @DisplayName("混用：name/index 字段先占列，order 字段填剩余空位（0 起、跳过已占用）")
    void bindMixedWithGapFilling() throws Exception {
        writeWorkbook(wb -> {
            Sheet sheet = wb.getSheetAt(0);
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("名称");
            header.createCell(1).setCellValue("数量");
            header.createCell(2).setCellValue("备注");
            Row data = sheet.createRow(1);
            data.createCell(0).setCellValue("foo");
            data.createCell(1).setCellValue(7);
            data.createCell(2).setCellValue("note");
        });
        MixedRow row = (MixedRow) resolve("m30").get(0);
        assertThat(row.count).as("name=数量 → 第 2 列").isEqualTo(7);
        assertThat(row.remark).as("index=2 → 第 3 列").isEqualTo("note");
        assertThat(row.text).as("order 填首个空位（第 1 列）").isEqualTo("foo");
    }

    @Test
    @DisplayName("表头匹配失败：fail-fast 报错并列出可用表头")
    void missingHeaderFailsFast() throws Exception {
        writeWorkbook(wb -> {
            Sheet sheet = wb.getSheetAt(0);
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("名称");
            header.createCell(1).setCellValue("数量");
            sheet.createRow(1).createCell(0).setCellValue("x");
        });
        assertThatThrownBy(() -> resolve("m31"))
                .isInstanceOf(ExcelException.class)
                .hasMessageContaining("不存在的列")
                .hasMessageContaining("可用表头");
    }

    @Test
    @DisplayName("重复表头：fail-fast 报错并指出两列")
    void duplicateHeaderFailsFast() throws Exception {
        writeWorkbook(wb -> {
            Sheet sheet = wb.getSheetAt(0);
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("金额");
            header.createCell(1).setCellValue("金额");
            sheet.createRow(1).createCell(0).setCellValue("x");
        });
        assertThatThrownBy(() -> resolve("m32"))
                .isInstanceOf(ExcelException.class)
                .hasMessageContaining("表头[金额] 重复");
    }

    @Test
    @DisplayName("name+index 同配：name 优先")
    void nameWinsOverIndex() throws Exception {
        writeWorkbook(wb -> {
            Sheet sheet = wb.getSheetAt(0);
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("名称");
            header.createCell(1).setCellValue("数量");
            Row data = sheet.createRow(1);
            data.createCell(0).setCellValue(999);
            data.createCell(1).setCellValue(7);
        });
        BothRow row = (BothRow) resolve("m33").get(0);
        assertThat(row.count).as("name=数量 指向第 2 列（index=0 被忽略）").isEqualTo(7);
    }

    @Test
    @DisplayName("旧注解回归：@BeanField(order) 仍生效（与 @ExcelField 并存兼容）")
    void legacyBeanFieldStillWorks() throws Exception {
        writeWorkbook(wb -> {
            Sheet sheet = wb.getSheetAt(0);
            sheet.createRow(0).createCell(0).setCellValue("表头");
            Row data = sheet.createRow(1);
            data.createCell(0).setCellValue("v1");
            data.createCell(1).setCellValue("v2");
        });
        LegacyRow row = (LegacyRow) resolve("m34").get(0);
        assertThat(row.col1).as("order=1 → 第 1 列").isEqualTo("v1");
        assertThat(row.col2).as("order=2 → 第 2 列").isEqualTo("v2");
    }

    @Test
    @DisplayName("JSON 入参不受 @ExcelField 影响：仍按 JSON 键与字段名绑定")
    void jsonBindingUnaffected() throws Exception {
        List<?> rows = resolveJson("m35", "[{\"col1\":\"a\",\"col2\":\"b\"}]");
        assertThat(rows).hasSize(1);
        JsonRow row = (JsonRow) rows.get(0);
        assertThat(row.getCol1()).isEqualTo("a");
        assertThat(row.getCol2()).isEqualTo("b");
    }

    // ───────────────── 声明式上传防护：@Excel(maxSize/accept) ─────────────────

    @Test
    @DisplayName("声明式防护：@Excel(maxSize) 超限在解析前拒绝（内容为垃圾字节，证明未进入解析）")
    void declarativeGuardMaxSize() throws Exception {
        writeBytes(new byte[2048]);            // 2KB 非 Excel 内容
        assertThatThrownBy(() -> resolveWithBinder("m8", null, "x.xlsx"))
                .isInstanceOf(ExcelException.class)
                .as("先于解析拦截（否则会报 excel 流式解析失败）")
                .hasMessageContaining("大小上限");
    }

    @Test
    @DisplayName("声明式防护：@Excel(accept) 扩展名白名单忽略大小写；未配置的端点默认不校验")
    void declarativeGuardAcceptAndDefaultOff() throws Exception {
        writeWorkbook(wb -> {
            Sheet sheet = wb.getSheetAt(0);
            Row row = sheet.createRow(0);
            row.createCell(0).setCellValue("v1");
        });
        // accept = xlsx，文件名 report.TXT（内容本身是合法 xlsx）：扩展名校验先拒，证明 guard 在解析前
        assertThatThrownBy(() -> resolveWithBinder("m9", null, "report.TXT"))
                .isInstanceOf(ExcelException.class)
                .hasMessageContaining("扩展名");
        // 未配置防护的桩（m4）：同样的 .TXT 文件名照常解析——默认关闭，行为不变
        assertThat(resolveWithBinder("m4", null, "report.TXT")).hasSize(1);
    }

    @Test
    @DisplayName("声明式防护：maxSize 配置非法 → 明确报错（不静默忽略）")
    void declarativeGuardBadMaxSize() throws Exception {
        writeWorkbook(wb -> {
            Sheet sheet = wb.getSheetAt(0);
            sheet.createRow(0).createCell(0).setCellValue("v1");
        });
        assertThatThrownBy(() -> resolveWithBinder("m10", null, "x.xlsx"))
                .isInstanceOf(ExcelException.class)
                .hasMessageContaining("maxSize 配置非法");
    }

    @Test
    @DisplayName("校验随绑定生效：参数标 @Valid 时校验器参与，错误聚合抛 ExcelException；未标 @Valid 不校验")
    void validAnnotationTriggersValidation() throws Exception {
        // 自定义校验器：一律判不合法
        org.springframework.web.bind.support.WebBindingInitializer initializer = binder ->
                binder.setValidator(new org.springframework.validation.Validator() {
                    @Override
                    public boolean supports(Class<?> clazz) {
                        return true;
                    }

                    @Override
                    public void validate(Object target, org.springframework.validation.Errors errors) {
                        errors.reject("invalid", "测试校验失败");
                    }
                });
        org.springframework.web.bind.support.DefaultDataBinderFactory factory =
                new org.springframework.web.bind.support.DefaultDataBinderFactory(initializer);
        writeWorkbook(wb -> {
            Sheet sheet = wb.getSheetAt(0);
            Row row = sheet.createRow(0);
            row.createCell(0).setCellValue("v1");
        });
        // 标注 @Valid → 触发校验（m5 桩）
        assertThatThrownBy(() -> resolveWithBinder("m5", factory))
                .isInstanceOf(ExcelException.class)
                .hasMessageContaining("数据校验不通过");
        // 未标注 @Valid → 不触发（m4 桩，同数据）
        assertThat(resolveWithBinder("m4", factory)).hasSize(1);
    }

    @Test
    @DisplayName("行级定位：非法枚举值解析失败，ExcelException 带行/列/字段/值")
    void positionedException() throws Exception {
        writeWorkbook(wb -> {
            Sheet sheet = wb.getSheetAt(0);
            Row row = sheet.createRow(0);
            row.createCell(5).setCellValue("NOT-A-COLOR");
        });
        assertThatThrownBy(() -> resolve("m1"))
                .isInstanceOf(ExcelException.class)
                .satisfies(e -> {
                    ExcelException ex = (ExcelException) e;
                    assertThat(ex.getRowIndex()).isEqualTo(1);
                    assertThat(ex.getColumnIndex()).isEqualTo(6);
                    assertThat(ex.getFieldName()).isEqualTo("color");
                    assertThat(ex.getCellValue()).isEqualTo("NOT-A-COLOR");
                });
    }
}
