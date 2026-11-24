package io.github.jevonsnotes.jevokit.excel.resolver;

import cn.hutool.core.util.StrUtil;
import cn.hutool.poi.excel.sax.Excel03SaxReader;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.opc.PackagePart;
import org.apache.poi.openxml4j.opc.PackagingURIHelper;
import org.apache.poi.xssf.eventusermodel.ReadOnlySharedStringsTable;
import org.apache.poi.xssf.eventusermodel.XSSFReader;
import org.apache.poi.xssf.model.Styles;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.parsers.SAXParser;
import javax.xml.parsers.SAXParserFactory;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Excel 行读取器（流式、低内存）：按文件头分流两种格式。Java 8 语法版本（2.7.x 线）。
 * <ul>
 *   <li><b>xlsx</b>（OOXML / ZIP 容器）：POI 官方 SAX 事件模型，见 {@link SheetHandler}；</li>
 *   <li><b>xls</b>（Excel 97-2003 / OLE2 容器）：委托 hutool {@link Excel03SaxReader}
 *       （BIFF 记录流读取，不存在下述 rId 假设问题，行为与引入本类之前一致）。</li>
 * </ul>
 *
 * <p><b>为什么 xlsx 不用 hutool {@code ExcelUtil.readBySax}（5.8.46）</b>：hutool 先按
 * workbook.xml 解析出 sheet 的 rId，再把 "rId 序号 - 1" 当作工作表下标过滤行——隐含假设
 * "rId1 = 第一个 sheet"。该假设仅对 Excel/WPS 生成的文件成立；POI 等程序生成的 xlsx 的
 * workbook.xml.rels 常为 rId1=sharedStrings、rId2=styles、rId3=sheet1，序号减一后与行过滤的
 * 下标对不上——**整表 0 行、不抛异常**（实测）。本类按工作表部件名（sheetN.xml）序流式定位，
 * 与视觉顺序一致，对两种来源均正确。
 *
 * <p>取值语义（转换层 {@code ExcelResolver#valueConvert} 依赖）：
 * <ul>
 *   <li>共享字符串 / 内联文本 / 公式字符串缓存 → String</li>
 *   <li>布尔 cell → Boolean</li>
 *   <li>数值 cell：按样式判定日期格式 → Date；否则整数 → Long、含小数 → Double</li>
 *   <li>错误 cell → 错误文本（如 #DIV/0!）；公式取缓存值（数值/字符串）</li>
 *   <li>全空行（含仅格式的空白单元格行）跳过；行内空 cell 以 null 占位（稀疏单元格按引用列号
 *       对齐，行尾空占位裁掉；单元格缺 r 属性时按出现顺序顺延列号）</li>
 *   <li>日期 cell 遵循工作簿的 1904 日期系统（{@code <workbookPr date1904>}）</li>
 * </ul>
 */
final class SheetRowReader {

    /** xlsx（OOXML）文件头：ZIP local file header "PK␃␄"。其余（OLE2 "D0 CF 11 E0…"）按 xls 处理。 */
    private static final byte[] ZIP_HEADER = {0x50, 0x4B, 0x03, 0x04};

    /** 行消费回调：视觉行号（0 基，与 hutool SAX 一致）与行单元格列表。 */
    @FunctionalInterface
    interface RowConsumer {
        void accept(long rowIndex, List<Object> rowCells);
    }

    private SheetRowReader() {
    }

    /**
     * 流式读取指定工作表（xlsx / xls 按文件头自动分流）。
     *
     * @param in          Excel 输入流
     * @param sheetIndex  工作表下标（0 基视觉顺序）
     * @param rowConsumer 行回调
     * @throws RuntimeException 文件格式非法或解析失败（由调用方包装为协议异常）
     */
    static void read(InputStream in, int sheetIndex, RowConsumer rowConsumer) {
        try {
            // 只窥探文件头、读完推回：不把整个上传读进内存
            PushbackInputStream stream = new PushbackInputStream(in, ZIP_HEADER.length);
            byte[] head = new byte[ZIP_HEADER.length];
            int n = 0;
            int read;
            while (n < head.length && (read = stream.read(head, n, head.length - n)) != -1) {
                n += read;
            }
            stream.unread(head, 0, n);
            if (n == ZIP_HEADER.length && Arrays.equals(head, ZIP_HEADER)) {
                readXlsx(stream, sheetIndex, rowConsumer);
            } else {
                readXls(stream, sheetIndex, rowConsumer);
            }
        } catch (Exception e) {
            throw new IllegalStateException("excel 流式解析失败：" + e.getMessage(), e);
        }
    }

    /**
     * xls（Excel 97-2003）：沿用 hutool 的 Excel03 事件读取器（引入本类之前 xls 即走这条路，
     * 取值口径不变）。
     */
    private static void readXls(InputStream in, int sheetIndex, RowConsumer rowConsumer) {
        new Excel03SaxReader(new cn.hutool.poi.excel.sax.handler.RowHandler() {
            @Override
            public void handle(int sheet, long rowIndex, List<Object> rowCells) {
                rowConsumer.accept(rowIndex, rowCells);
            }
        }).read(in, sheetIndex);
    }

    private static void readXlsx(InputStream in, int sheetIndex, RowConsumer rowConsumer) throws Exception {
        OPCPackage pkg = OPCPackage.open(in);
        try {
            XSSFReader reader = new XSSFReader(pkg);
            Styles styles = safeStyles(reader);
            ReadOnlySharedStringsTable strings = safeSharedStrings(pkg);
            // 收集全部工作表部件名，按 sheetN 的数字序取第 N 个（XSSFReader 无公共 API 给出 relId）
            List<String> worksheetNames = new ArrayList<String>(4);
            for (PackagePart part : pkg.getParts()) {
                String name = part.getPartName().getName();
                if (name.startsWith("/xl/worksheets/sheet") && name.endsWith(".xml")) {
                    worksheetNames.add(name);
                }
            }
            worksheetNames.sort((a, b) -> Integer.compare(sheetOrder(a), sheetOrder(b)));
            if (sheetIndex < 0 || sheetIndex >= worksheetNames.size()) {
                return;   // 下标越界：与原语义一致（无行回调）
            }
            InputStream sheetStream = pkg.getPart(
                            PackagingURIHelper.createPartName(worksheetNames.get(sheetIndex)))
                    .getInputStream();
            SheetHandler handler = new SheetHandler(styles, strings, use1904DateSystem(reader), rowConsumer);
            SAXParserFactory factory = SAXParserFactory.newInstance();
            factory.setNamespaceAware(false);
            SAXParser parser = factory.newSAXParser();
            parser.parse(new InputSource(sheetStream), handler);
        } finally {
            pkg.revert();
        }
    }

    /**
     * 1904 日期系统判定（Mac Excel 2011 及更早/部分第三方生成器）：workbook.xml 的
     * {@code <workbookPr date1904="1|true"/>}。未开启即 1900 系统（默认）。
     */
    private static boolean use1904DateSystem(XSSFReader reader) {
        try (InputStream wb = reader.getWorkbookData()) {
            byte[] bytes = new byte[8192];   // workbookPr 位于文档头部，8K 足够
            StringBuilder sb = new StringBuilder();
            int n;
            while (sb.length() < 8192 && (n = wb.read(bytes)) != -1) {
                sb.append(new String(bytes, 0, n, StandardCharsets.UTF_8));
            }
            Matcher m = Pattern.compile("<workbookPr\\b[^>]*\\sdate1904\\s*=\\s*\"(1|true)\"")
                    .matcher(sb);
            return m.find();
        } catch (Exception e) {
            return false;
        }
    }

    /** 工作表部件名排序键（sheet1.xml < sheet2.xml … 按数字部分）。 */
    private static int sheetOrder(String partName) {
        String digits = partName.replaceAll("\\D+", "");
        return digits.isEmpty() ? 0 : Integer.parseInt(digits);
    }

    private static Styles safeStyles(XSSFReader reader) {
        try {
            return reader.getStylesTable();
        } catch (Exception ignored) {
            return null;
        }
    }

    private static ReadOnlySharedStringsTable safeSharedStrings(OPCPackage pkg) {
        try {
            return new ReadOnlySharedStringsTable(pkg);
        } catch (Exception ignored) {
            return null;
        }
    }

    /**
     * 精简 cell SAX 处理器：只关心 sheetData/c/row/v/is 结构。
     */
    private static final class SheetHandler extends DefaultHandler {

        private final Styles styles;
        private final ReadOnlySharedStringsTable strings;
        private final RowConsumer rowConsumer;

        private final boolean use1904DateSystem;

        private long rowIndex = -1;
        private List<Object> rowCells;
        private String cellType;
        private int cellStyleIndex = -1;
        private final StringBuilder text = new StringBuilder();
        private boolean inCell;
        private boolean inValue;   // 仅累积 <v>（值）与内联 <t>（文本）内容，跳过 <f> 公式串
        private int lastColumn = -1;   // 当前行已出现的最大列号（cell 缺 r 属性时顺延）
        private int cellColumn = -1;
        private boolean rowHasValue;   // 行内是否出现过非空值（全空行跳过）

        SheetHandler(Styles styles, ReadOnlySharedStringsTable strings,
                     boolean use1904DateSystem, RowConsumer rowConsumer) {
            this.styles = styles;
            this.strings = strings;
            this.use1904DateSystem = use1904DateSystem;
            this.rowConsumer = rowConsumer;
        }

        @Override
        public void startElement(String uri, String localName, String qName, Attributes attributes) {
            if ("row".equals(qName)) {
                String r = attributes.getValue("r");
                // 行号缺 r 属性时按出现顺序顺延（部分第三方生成器省略 r）
                rowIndex = StrUtil.isBlank(r) ? rowIndex + 1 : Long.parseLong(r) - 1;
                rowCells = new ArrayList<Object>();
                lastColumn = -1;
                rowHasValue = false;
            } else if ("c".equals(qName)) {
                inCell = true;
                text.setLength(0);
                cellColumn = columnIndex(attributes.getValue("r"));   // -1 = 缺 r 属性，落盘时顺延
                cellType = attributes.getValue("t");
                String s = attributes.getValue("s");
                cellStyleIndex = StrUtil.isBlank(s) ? -1 : Integer.parseInt(s);
            } else if ("v".equals(qName) || "t".equals(qName)) {
                inValue = inCell;   // 公式 <f> 不累积
            }
            // 其余元素忽略
        }

        @Override
        public void characters(char[] ch, int start, int length) {
            if (inCell && inValue) {
                text.append(ch, start, length);
            }
        }

        @Override
        public void endElement(String uri, String localName, String qName) {
            if ("v".equals(qName) || "t".equals(qName)) {
                inValue = false;
            }
            if ("c".equals(qName) && inCell) {
                inCell = false;
                if (cellColumn < 0) {
                    cellColumn = lastColumn + 1;   // 缺 r 属性：按出现顺序顺延
                }
                lastColumn = cellColumn;
                Object value = cellValue();
                while (rowCells.size() <= cellColumn) {
                    rowCells.add(null);
                }
                rowCells.set(cellColumn, value);
                if (value != null) {
                    rowHasValue = true;
                }
            } else if ("row".equals(qName) && rowCells != null) {
                if (rowHasValue) {   // 全空行（含仅格式的空白单元格行）跳过
                    int last = rowCells.size() - 1;
                    while (last >= 0 && rowCells.get(last) == null) {
                        last--;   // 去掉尾部空占位
                    }
                    rowConsumer.accept(rowIndex, new ArrayList<Object>(rowCells.subList(0, last + 1)));
                }
                rowCells = null;
            }
        }

        /** 按 cell 类型产出原始值（数值 typed：整数 Long / 小数 Double；日期 Date）。 */
        private Object cellValue() {
            String raw = text.toString();
            if (StrUtil.isBlank(raw)) {
                return null;
            }
            if (cellType == null) {
                return numericValue(raw);
            }
            if ("s".equals(cellType)) {
                return strings == null ? null : strings.getItemAt(Integer.parseInt(raw.trim())).getString();
            }
            if ("inlineStr".equals(cellType) || "str".equals(cellType)) {
                return raw;
            }
            if ("b".equals(cellType)) {
                return "1".equals(raw.trim()) || "true".equalsIgnoreCase(raw.trim());
            }
            if ("e".equals(cellType)) {
                return raw;   // 错误值文本
            }
            return numericValue(raw);
        }

        /** 数值 cell：按样式判日期（→Date，Excel 序列值）；整数→Long、含小数→Double。 */
        private Object numericValue(String raw) {
            String trimmed = raw.trim();
            try {
                double d = Double.parseDouble(trimmed);
                if (isDateStyle()) {
                    return org.apache.poi.ss.usermodel.DateUtil.getJavaDate(d, use1904DateSystem);
                }
                return isWhole(d) ? (Object) (long) d : (Object) d;
            } catch (NumberFormatException e) {
                return raw;   // 非数值文本原样返回
            }
        }

        /** 样式判定：cell 的 style 索引对应格式是否为日期格式（与 Excel 显示口径一致）。 */
        private boolean isDateStyle() {
            if (styles == null || cellStyleIndex < 0) {
                return false;
            }
            try {
                org.apache.poi.ss.usermodel.CellStyle style = styles.getStyleAt(cellStyleIndex);
                if (style instanceof XSSFCellStyle) {
                    XSSFCellStyle xssfStyle = (XSSFCellStyle) style;
                    int fmtIndex = xssfStyle.getDataFormat();
                    String fmt = xssfStyle.getDataFormatString();
                    return org.apache.poi.ss.usermodel.DateUtil.isADateFormat(fmtIndex, fmt);
                }
                return org.apache.poi.ss.usermodel.DateUtil.isADateFormat(style.getDataFormat(), style.getDataFormatString());
            } catch (Exception e) {
                return false;
            }
        }

        private static boolean isWhole(double d) {
            return d == Math.rint(d) && !Double.isInfinite(d) && Math.abs(d) < 9.007199254740992E15;
        }

        /** 单元格引用（如 "C12"）→ 0 基列号。 */
        private static int columnIndex(String ref) {
            if (StrUtil.isBlank(ref)) {
                return -1;
            }
            int col = 0;
            for (char c : ref.toCharArray()) {
                if (c >= 'A' && c <= 'Z') {
                    col = col * 26 + (c - 'A' + 1);
                } else {
                    break;
                }
            }
            return col - 1;
        }
    }
}
