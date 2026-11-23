package io.github.jevonsnotes.jevokit.excel.resolver;

import cn.hutool.core.util.StrUtil;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.opc.PackagePart;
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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * xlsx 行读取器（POI 官方 SAX 事件模型，流式、低内存）。Java 8 语法版本（2.7.x 线）。
 *
 * <p><b>为什么不用 hutool {@code ExcelUtil.readBySax}</b>：hutool 以 "rId(sheetIndex+1)"
 * 定位工作表，隐含假设 "rId1 = 第一个 sheet"——该假设仅对 Excel/WPS 生成的文件成立；
 * POI 等程序生成的 xlsx 的 workbook.xml.rels 常为 rId1=sharedStrings、rId2=styles、
 * rId3=sheet1，hutool 会把 sharedStrings.xml 当工作表解析——**静默 0 行、无异常**。
 * 本类按工作表部件名（sheetN.xml）序流式定位，与视觉顺序一致，对两种来源均正确。
 *
 * <p>取值语义与 hutool SAX 对齐（转换层 {@code ExcelResolver#valueConvert} 依赖）：
 * <ul>
 *   <li>共享字符串 / 内联文本 / 公式字符串缓存 → String</li>
 *   <li>布尔 cell → Boolean</li>
 *   <li>数值 cell：按样式判定日期格式 → Date；否则整数 → Long、含小数 → Double</li>
 *   <li>错误 cell → 错误文本（如 #DIV/0!）</li>
 *   <li>空行跳过；行内空 cell 以 null 占位（稀疏单元格按列引用对齐列号）</li>
 * </ul>
 */
final class SheetRowReader {

    /** 行消费回调：视觉行号（0 基，与 hutool SAX 一致）与行单元格列表。 */
    @FunctionalInterface
    interface RowConsumer {
        void accept(long rowIndex, List<Object> rowCells);
    }

    private SheetRowReader() {
    }

    /**
     * 流式读取指定工作表。
     *
     * @param in          xlsx 输入流
     * @param sheetIndex  工作表下标（0 基视觉顺序）
     * @param rowConsumer 行回调
     * @throws RuntimeException 文件格式非法或解析失败（由调用方包装为协议异常）
     */
    static void read(InputStream in, int sheetIndex, RowConsumer rowConsumer) {
        try {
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
                worksheetNames.sort(new Comparator<String>() {
                    @Override
                    public int compare(String a, String b) {
                        return Integer.compare(sheetOrder(a), sheetOrder(b));
                    }
                });
                if (sheetIndex < 0 || sheetIndex >= worksheetNames.size()) {
                    return;   // 下标越界：与原语义一致（无行回调）
                }
                InputStream sheetStream = pkg.getPart(
                        org.apache.poi.openxml4j.opc.PackagingURIHelper.createPartName(worksheetNames.get(sheetIndex)))
                        .getInputStream();
                SheetHandler handler = new SheetHandler(styles, strings, rowConsumer);
                SAXParserFactory factory = SAXParserFactory.newInstance();
                factory.setNamespaceAware(false);
                SAXParser parser = factory.newSAXParser();
                parser.parse(new InputSource(sheetStream), handler);
            } finally {
                pkg.revert();
            }
        } catch (Exception e) {
            throw new IllegalStateException("xlsx 流式解析失败：" + e.getMessage(), e);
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

        private long rowIndex;
        private List<Object> rowCells;
        private String cellType;
        private String cellRef;
        private int cellStyleIndex = -1;
        private final StringBuilder text = new StringBuilder();
        private boolean inCell;
        private boolean inValue;   // 仅累积 <v>（值）与内联 <t>（文本）内容，跳过 <f> 公式串
        private int maxColumn;

        SheetHandler(Styles styles, ReadOnlySharedStringsTable strings, RowConsumer rowConsumer) {
            this.styles = styles;
            this.strings = strings;
            this.rowConsumer = rowConsumer;
        }

        @Override
        public void startElement(String uri, String localName, String qName, Attributes attributes) {
            if ("row".equals(qName)) {
                String r = attributes.getValue("r");
                rowIndex = StrUtil.isBlank(r) ? rowIndex : Long.parseLong(r) - 1;
                rowCells = new ArrayList<Object>();
                maxColumn = -1;
            } else if ("c".equals(qName)) {
                inCell = true;
                text.setLength(0);
                cellRef = attributes.getValue("r");
                cellType = attributes.getValue("t");
                String s = attributes.getValue("s");
                cellStyleIndex = StrUtil.isBlank(s) ? -1 : Integer.parseInt(s);
            } else if ("v".equals(qName) || "t".equals(qName)) {
                inValue = inCell;   // 公式 <f> 不累积
            }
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
                int column = columnIndex(cellRef);
                Object value = cellValue();
                if (column >= 0) {
                    while (rowCells.size() <= column) {
                        rowCells.add(null);
                    }
                    rowCells.set(column, value);
                    maxColumn = Math.max(maxColumn, column);
                }
            } else if ("row".equals(qName) && rowCells != null) {
                if (maxColumn >= 0) {   // 空行跳过（与原 hutool 行为一致）
                    rowConsumer.accept(rowIndex, new ArrayList<Object>(rowCells.subList(0, maxColumn + 1)));
                }
                rowCells = null;
            }
        }

        /** 按 cell 类型产出原始值（与 hutool SAX 的类型口径对齐）。 */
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
                    return org.apache.poi.ss.usermodel.DateUtil.getJavaDate(d);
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
