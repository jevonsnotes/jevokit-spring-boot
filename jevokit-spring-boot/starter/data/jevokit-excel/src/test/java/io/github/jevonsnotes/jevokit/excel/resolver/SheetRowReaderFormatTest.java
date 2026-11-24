package io.github.jevonsnotes.jevokit.excel.resolver;

import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.DataFormat;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.openxmlformats.schemas.spreadsheetml.x2006.main.CTCell;
import org.openxmlformats.schemas.spreadsheetml.x2006.main.STCellType;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * SheetRowReader 格式/边界用例：内联字符串、缺 r 属性的顺序回退、全空行跳过、
 * 1904 日期系统（Mac Excel 历史文件）。Java 8 语法版本（2.7.x 线）。
 */
class SheetRowReaderFormatTest {

    private static final class ReadRow {
        final long index;
        final List<Object> cells;

        ReadRow(long index, List<Object> cells) {
            this.index = index;
            this.cells = cells;
        }
    }

    private static List<ReadRow> read(byte[] xlsx) {
        List<ReadRow> rows = new ArrayList<ReadRow>();
        SheetRowReader.read(new ByteArrayInputStream(xlsx), 0,
                (r, cells) -> rows.add(new ReadRow(r, cells)));
        return rows;
    }

    private static byte[] toBytes(XSSFWorkbook wb) throws IOException {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            wb.write(out);
            return out.toByteArray();
        }
    }

    /** 替换 zip 内某一部件的内容（用于构造缺 r 属性等第三方生成器形态）。 */
    private static byte[] rewriteZip(byte[] xlsx, String partName, UnaryOperator<String> fn)
            throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipInputStream zin = new ZipInputStream(new ByteArrayInputStream(xlsx));
             ZipOutputStream zout = new ZipOutputStream(out)) {
            ZipEntry entry;
            while ((entry = zin.getNextEntry()) != null) {
                byte[] data = readEntry(zin);     // 不关流（hutool readBytes 会关闭 ZipInputStream）
                if (partName.equals(entry.getName())) {
                    data = fn.apply(new String(data, StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8);
                }
                zout.putNextEntry(new ZipEntry(entry.getName()));
                zout.write(data);
                zout.closeEntry();
            }
            zout.finish();
        }
        return out.toByteArray();
    }

    /** 读完当前 zip 条目（Java 8 无 readAllBytes，且不能关闭 ZipInputStream）。 */
    private static byte[] readEntry(ZipInputStream zin) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] tmp = new byte[8192];
        int n;
        while ((n = zin.read(tmp)) != -1) {
            buf.write(tmp, 0, n);
        }
        return buf.toByteArray();
    }

    @Test
    @DisplayName("内联字符串（t=inlineStr）：与共享字符串同口径取文本")
    void inlineStringRead() throws Exception {
        byte[] bytes;
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("S");
            Row row = sheet.createRow(0);
            row.createCell(0).setCellValue("shared");
            XSSFCell inline = (XSSFCell) row.createCell(1);
            inline.setCellValue("placeholder");
            CTCell ct = inline.getCTCell();
            ct.unsetV();
            ct.setT(STCellType.INLINE_STR);
            ct.addNewIs().setT("inline text");
            row.createCell(2).setCellValue(7);
            bytes = toBytes(wb);
        }
        List<ReadRow> rows = read(bytes);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).cells).containsExactly("shared", "inline text", 7L);
    }

    @Test
    @DisplayName("单元格/行缺 r 属性：按出现顺序顺延（第三方生成器省略 r 的形态）")
    void missingCellAndRowReferencesFallBackToSequential() throws Exception {
        byte[] bytes;
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("S");
            Row row = sheet.createRow(0);
            row.createCell(0).setCellValue("a");
            row.createCell(1).setCellValue(2);
            bytes = toBytes(wb);
        }
        byte[] stripped = rewriteZip(bytes, "xl/worksheets/sheet1.xml",
                xml -> xml.replaceAll("\\s+r=\"[^\"]*\"", ""));
        List<ReadRow> rows = read(stripped);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).index).as("行号顺延").isZero();
        assertThat(rows.get(0).cells).containsExactly("a", 2L);
    }

    @Test
    @DisplayName("逐行回调：仅格式的空白行也回调（空行是否保留由解析层 @Excel(emptyRows) 决定），行尾空占位裁掉")
    void blankRowsReportedAndTrailingNullsTrimmed() throws Exception {
        byte[] bytes;
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("S");
            sheet.createRow(0).createCell(0).setCellValue("a");
            CellStyle style = wb.createCellStyle();
            sheet.createRow(1).createCell(0).setCellStyle(style); // 仅格式的空白单元格
            sheet.createRow(2).createCell(2).setCellValue("b");   // 稀疏行：A/B 空、C 有值
            bytes = toBytes(wb);
        }
        List<ReadRow> rows = read(bytes);
        assertThat(rows).extracting(r -> r.index).as("空行不丢给读取层").containsExactly(0L, 1L, 2L);
        assertThat(rows.get(1).cells).as("空白行：无数据单元格").isEmpty();
        assertThat(rows.get(2).cells).as("行尾空占位裁掉").containsExactly(null, null, "b");
    }

    @Test
    @DisplayName("1904 日期系统（workbookPr date1904）：日期列按 1904 基准还原，不偏 1462 天")
    void date1904Workbook() throws Exception {
        Calendar c = Calendar.getInstance();
        c.set(2026, Calendar.JANUARY, 2, 3, 4, 5);
        c.set(Calendar.MILLISECOND, 0);
        Date expected = c.getTime();
        byte[] bytes;
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            // 新工作簿已带 workbookPr（date1904="false"），改值即可（addNewWorkbookPr 会写出重复元素）
            wb.getCTWorkbook().getWorkbookPr().setDate1904(true);
            Sheet sheet = wb.createSheet("S");
            CellStyle dateStyle = wb.createCellStyle();
            DataFormat fmt = wb.getCreationHelper().createDataFormat();
            dateStyle.setDataFormat(fmt.getFormat("yyyy-mm-dd hh:mm:ss"));
            Row row = sheet.createRow(0);
            org.apache.poi.ss.usermodel.Cell dateCell = row.createCell(0);
            dateCell.setCellValue(expected);
            dateCell.setCellStyle(dateStyle);
            bytes = toBytes(wb);
        }
        List<ReadRow> rows = read(bytes);
        assertThat(rows).hasSize(1);
        Object value = rows.get(0).cells.get(0);
        assertThat(value).isInstanceOf(Date.class);
        assertThat(((Date) value).getTime()).as("1904 基准还原").isEqualTo(expected.getTime());
    }
}
