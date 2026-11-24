package io.github.jevonsnotes.jevokit.excel.resolver;

import cn.hutool.core.collection.CollectionUtil;
import cn.hutool.core.date.DateUtil;
import cn.hutool.core.date.DateTime;
import cn.hutool.core.util.ReflectUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.IOUtils;
import org.springframework.beans.BeanUtils;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.validation.DataBinder;
import org.springframework.validation.Errors;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import io.github.jevonsnotes.jevokit.core.annotation.EmptyRows;
import io.github.jevonsnotes.jevokit.core.annotation.Excel;
import io.github.jevonsnotes.jevokit.core.annotation.ExcelField;
import io.github.jevonsnotes.jevokit.core.exception.ExcelException;
import io.github.jevonsnotes.jevokit.core.util.FieldUtil;
import io.github.jevonsnotes.jevokit.excel.util.ExcelUploadGuard;
import io.github.jevonsnotes.jevokit.excel.vo.ExcelRow;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.Part;
import jakarta.validation.Valid;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;

 /**
 * 上传excel解析器
 * 支持格式：json、multipart/form-data
 */
@Slf4j
public class ExcelResolver implements HandlerMethodArgumentResolver {
    private static final String CHARSET = "utf-8";

    @Override
    /**
    * 支持性判定：参数带 @Excel 注解即接管。
    * @param parameter 目标参数
    * @return true=带 @Excel 注解
    */
    public boolean supportsParameter(MethodParameter parameter) {
        return parameter.hasParameterAnnotation(Excel.class) && List.class.isAssignableFrom(parameter.getParameter().getType());
    }

    @Override
    /**
    * 解析绑定：multipart 文件按字段声明的列绑定方式展开为 List&lt;T&gt;（@ExcelField name 表头名 &gt;
    * index 列索引 &gt; order 顺序；全无 name/index 时字段序=列序 1:1 与旧语义一致），JSON 数组请求体
    * 按 JSON 键与字段名绑定；泛型支持 {@code List<T>} 与 {@code List<ExcelRow<T>>}（后者自动填充
    * Excel 视觉行号）；参数同时标注 {@code @Valid} 时校验随绑定生效（逐行校验，错误聚合抛出）。
    * @param parameter 目标参数
    * @param modelAndViewContainer 视图容器（未参与）
    * @param webRequest 当前请求
    * @param webDataBinderFactory 绑定工厂（校验挂载）
    * @return 绑定完成的参数值（List 形态）
    * @throws Exception 解析/绑定失败
    */
    public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer modelAndViewContainer, NativeWebRequest webRequest, WebDataBinderFactory webDataBinderFactory) throws Exception {
        String msgTemplate = "ExcelResolver Servlet Path : {} ";
        Excel excel = parameter.getParameterAnnotation(Excel.class);
        try {
            HttpServletRequest request = webRequest.getNativeRequest(HttpServletRequest.class);
            log.debug(msgTemplate,request.getServletPath());
            BindingTarget target = resolveBindingTarget(parameter);
            int firstRowNum = excel.ignoreRows();
            List<Object> vos = new ArrayList<>();

            if(request.getContentType().contains(MediaType.APPLICATION_JSON_VALUE)){
                String jsonStr = IOUtils.toString(request.getInputStream(), CHARSET);
                List<?> parsed = JSONUtil.toList(JSONUtil.parseArray(jsonStr), target.rowClass);
                // JSON 无 Excel 行号：行号取数组序号（1 基），ignoreRows 语义与 multipart 一致
                for (int i = firstRowNum; i < parsed.size(); i++) {
                    vos.add(target.wrap(parsed.get(i), i + 1));
                }
            } else if(request.getContentType().contains(MediaType.MULTIPART_FORM_DATA_VALUE)) {
                Collection<Part> parts = request.getParts();
                Part part = null;
                if (CollectionUtil.isNotEmpty(parts)) {
                    for (Part temp : parts) {
                        if ((StrUtil.isBlank(excel.param()) && (temp.getName().equals(parameter.getParameterName()) || parts.size() == 1))
                                || temp.getName().equals(excel.param())) {
                            part = temp;
                            break;
                        }
                    }
                }

                if (part != null) {
                    // 声明式上传防护（可选）：@Excel(maxSize/accept) 配置了才校验，且先于解析执行
                    applyDeclarativeGuard(part, excel);
                    // POI 官方 SAX 流式读取（hutool readBySax 以 rId(n+1) 定位 sheet，对 POI 等程序
                    // 生成的 xlsx 会误读 sharedStrings——静默 0 行，故不用；见 SheetRowReader 类注释）。
                    // 逐行回调全量收集（含表头行/空行），表头行与数据行的分流由列绑定计划决定
                    List<RowData> collected = new ArrayList<>();
                    SheetRowReader.read(part.getInputStream(), excel.sheet(), (rowIndex, rowCells) ->
                            collected.add(new RowData((int) (rowIndex + 1), rowCells)));
                    // 列绑定计划：name>index>order；name 模式下 headerIndex 指定表头行（fail-fast 校验）
                    ColumnPlan plan = buildColumnPlan(target.rowClass, excel, collected);
                    List<RowData> dataRows = new ArrayList<>(collected.size());
                    for (RowData row : collected) {
                        if (row.rowNum - 1 >= plan.firstDataRow) {
                            dataRows.add(row);
                        }
                    }
                    // 空行策略（默认 TRIM_TRAILING：只去掉最后一个有数据的行之后的空行）
                    for (RowData row : applyEmptyRowsPolicy(dataRows, excel.emptyRows())) {
                        vos.add(bindRow(target, row, excel, plan));
                    }
                }
            } else {
                throw new ExcelException("unsupported contentType: "+request.getContentType()+"! Allowed is "+ MediaType.APPLICATION_JSON_VALUE +" and "+MediaType.MULTIPART_FORM_DATA_VALUE+".");
            }
            // 校验随绑定生效：参数同时标注 @Valid 时逐行触发 Bean Validation（仅注解形态）
            validateIfAnnotated(parameter, webDataBinderFactory, webRequest, vos);
            return vos;
        } catch (ExcelException e) {
            throw e;   // 行级定位异常原样上抛（保留定位信息，不再二次包装）
        } catch (Exception e) {
            throw new ExcelException(e);
        }
    }

    /**
     * 声明式上传防护：{@code @Excel(maxSize/accept)} 配置了才生效（默认关闭，行为不变），
     * 校验走 {@link ExcelUploadGuard}（扩展名 / MIME / 大小三层），先于文件解析执行。
     */
    private void applyDeclarativeGuard(Part part, Excel excel) {
        long maxSizeBytes = 0L;
        if (StrUtil.isNotBlank(excel.maxSize())) {
            try {
                maxSizeBytes = org.springframework.util.unit.DataSize.parse(excel.maxSize().trim()).toBytes();
            } catch (RuntimeException e) {
                throw new ExcelException("maxSize 配置非法（示例：5MB / 512KB / 1048576）：" + excel.maxSize(), e);
            }
        }
        if (maxSizeBytes > 0 || excel.accept().length > 0) {
            ExcelUploadGuard.guard(part, maxSizeBytes, excel.accept());
        }
    }

    /**
     * 空行策略过滤：
     * <ul>
     *   <li>{@link EmptyRows#TRIM_TRAILING}（默认）：去掉最后一个有数据行之后的空行，中间空行保留；</li>
     *   <li>{@link EmptyRows#DROP_ALL}：去掉所有空行；</li>
     *   <li>{@link EmptyRows#KEEP_ALL}：全部保留。</li>
     * </ul>
     * "空行"指文件里存在但没有数据值的行（仅格式的空白行也算；文件里根本不存在的行不合成）。
     */
    private List<RowData> applyEmptyRowsPolicy(List<RowData> rows, EmptyRows policy) {
        EmptyRows effective = policy == null ? EmptyRows.TRIM_TRAILING : policy;
        if (effective == EmptyRows.KEEP_ALL) {
            return rows;
        }
        if (effective == EmptyRows.DROP_ALL) {
            List<RowData> kept = new ArrayList<>(rows.size());
            for (RowData row : rows) {
                if (!isEmptyRow(row)) {
                    kept.add(row);
                }
            }
            return kept;
        }
        int last = rows.size() - 1;
        while (last >= 0 && isEmptyRow(rows.get(last))) {
            last--;
        }
        return new ArrayList<>(rows.subList(0, last + 1));
    }

    /** 空行判定：无单元格，或全部单元格为空值/空白文本。 */
    private static boolean isEmptyRow(RowData row) {
        for (Object value : row.cells) {
            if (value == null) {
                continue;
            }
            if (!(value instanceof String) || !((String) value).trim().isEmpty()) {
                return false;
            }
        }
        return true;
    }

    /** 单行绑定：按列绑定计划写字段，失败抛带行/列/字段/值定位的异常。 */
    private Object bindRow(BindingTarget target, RowData row, Excel excel, ColumnPlan plan) {
        Class<?> clazz = target.rowClass;
        Object o;
        try {
            o = BeanUtils.instantiateClass(clazz);
        } catch (RuntimeException e) {
            // 接口/抽象类/无无参构造器：给出可定位的声明错误，而不是把 BeanInstantiationException 原样透出
            throw new ExcelException("行对象无法实例化（需为具体类且有无参构造器）：" + clazz.getName(), e);
        }
        for (Field field : plan.fields) {
            Integer column = plan.columns.get(field);
            if (column == null || column >= row.cells.size()) {
                continue;   // 绑定列在行宽度之外：留默认值（与旧行为一致）
            }
            Object cellValue = row.cells.get(column);
            try {
                ReflectUtil.setFieldValue(o, field, valueConvert(field, cellValue, excel));
            } catch (Exception e) {
                log.error("data parse exception : row[{}] col[{}] field[{}] value[{}]",
                        row.rowNum, column + 1, field.getName(), cellValue);
                // 行级定位：行号为 Excel 视觉行号（1 基）、列号为绑定列（1 基）；整单抛语义不变，仅补诊断
                throw new ExcelException("解析失败：行 " + row.rowNum + " 列 " + (column + 1)
                        + " 字段[" + field.getName() + "] 值[" + cellValue + "] 转 "
                        + field.getType().getSimpleName() + " 失败：" + e.getMessage(),
                        row.rowNum, column + 1, field.getName(), cellValue);
            }
        }
        return target.wrap(o, row.rowNum);
    }

    /**
     * 列绑定计划：解析每个字段绑定的列下标（0 基）。优先级 {@code @ExcelField name（表头名）>
     * index（列索引）> order（顺序填空位）}；全部字段都未配置 name/index 时与旧语义一致
     * （字段序 = 列序 1:1）。name 模式下表头行由 {@code @Excel(headerIndex)} 指定（默认首行），
     * 数据行起点 = max(headerIndex+1, ignoreRows)；匹配不到表头、表头重复、显式列被重复绑定
     * 均 fail-fast 报错。
     */
    private ColumnPlan buildColumnPlan(Class<?> rowClass, Excel excel, List<RowData> collected) {
        List<Field> fields = FieldUtil.getOrderDeclaredField(rowClass);
        Map<Field, Integer> columns = new LinkedHashMap<>();
        Map<Integer, Field> columnOwner = new LinkedHashMap<>();
        boolean anyName = false;
        for (Field field : fields) {
            if (StrUtil.isNotBlank(bindingName(field))) {
                anyName = true;
                break;
            }
        }
        Map<String, Integer> headerMap = Collections.emptyMap();
        List<String> headerTexts = Collections.emptyList();
        int totalRows = collected.isEmpty() ? 0 : collected.get(collected.size() - 1).rowNum;
        if (anyName) {
            int headerRowNum = excel.headerIndex() + 1;   // 视觉 1 基
            RowData headerRow = null;
            for (RowData row : collected) {
                if (row.rowNum == headerRowNum) {
                    headerRow = row;
                    break;
                }
            }
            if (headerRow == null) {
                throw new ExcelException("表头行不存在：@Excel(headerIndex = " + excel.headerIndex()
                        + ") 指向第 " + headerRowNum + " 行，文件共 " + totalRows + " 行");
            }
            headerMap = new LinkedHashMap<>();
            headerTexts = new ArrayList<>();
            for (int c = 0; c < headerRow.cells.size(); c++) {
                Object value = headerRow.cells.get(c);
                if (value == null) {
                    continue;   // 空表头单元格：不可按名匹配（index/order 字段仍可绑该列）
                }
                String text = String.valueOf(value).trim();
                if (text.isEmpty()) {
                    continue;
                }
                Integer previous = headerMap.put(text, c);
                if (previous != null) {
                    throw new ExcelException("表头[" + text + "] 重复：第 " + (previous + 1) + " 列与第 "
                            + (c + 1) + " 列同名，请修正文件或对重复列改用 @ExcelField(index) 绑定");
                }
                headerTexts.add(text);
            }
        }
        // 第一遍：name / index 显式绑定
        for (Field field : fields) {
            ExcelField annotation = field.getAnnotation(ExcelField.class);
            if (annotation == null) {
                continue;   // 无注解字段：走 order 填空位
            }
            String name = annotation.name().trim();
            int index = annotation.index();
            if (!name.isEmpty()) {
                if (index >= 0) {
                    log.warn("excel field [{}] 同时配置 name 与 index，按 name 匹配（name 优先）", field.getName());
                }
                Integer column = headerMap.get(name);
                if (column == null) {
                    throw new ExcelException("表头匹配失败：字段[" + field.getName() + "] 声明的表头[" + name
                            + "] 在表头行（第 " + (excel.headerIndex() + 1) + " 行）中不存在；可用表头（共 "
                            + headerTexts.size() + " 个）：" + headerPreview(headerTexts));
                }
                claim(columns, columnOwner, field, column);
            } else if (index >= 0) {
                claim(columns, columnOwner, field, index);
            }
        }
        // 第二遍：order 字段（含无注解字段）按排序依次填未被占用的列
        int cursor = 0;
        for (Field field : fields) {
            if (columns.containsKey(field)) {
                continue;
            }
            while (columnOwner.containsKey(cursor)) {
                cursor++;
            }
            columns.put(field, cursor);
            columnOwner.put(cursor, field);
            cursor++;
        }
        int firstDataRow = anyName ? Math.max(excel.headerIndex() + 1, excel.ignoreRows()) : excel.ignoreRows();
        return new ColumnPlan(fields, columns, firstDataRow);
    }

    /** 字段的 @ExcelField.name（trim；无注解返回空串）。 */
    private static String bindingName(Field field) {
        ExcelField annotation = field.getAnnotation(ExcelField.class);
        return annotation == null ? "" : annotation.name().trim();
    }

    /** 显式绑定一列；该列已被其他字段绑定时 fail-fast。 */
    private static void claim(Map<Field, Integer> columns, Map<Integer, Field> columnOwner, Field field, int column) {
        Field previous = columnOwner.get(column);
        if (previous != null) {
            throw new ExcelException("列 " + (column + 1) + " 被重复绑定：字段[" + previous.getName()
                    + "] 与字段[" + field.getName() + "]，请检查 @ExcelField 的 name/index 配置");
        }
        columns.put(field, column);
        columnOwner.put(column, field);
    }

    /** 可用表头预览：超过 10 个截断计数（上百列时报错消息不爆）。 */
    private static String headerPreview(List<String> texts) {
        if (texts.isEmpty()) {
            return "(无)";
        }
        int limit = Math.min(texts.size(), 10);
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < limit; i++) {
            if (i > 0) {
                sb.append("、");
            }
            sb.append(texts.get(i));
        }
        return sb.append(texts.size() > 10 ? " …]" : "]").toString();
    }

    /**
     * 值转换。
     * <p>语义要点：
     * <ul>
     *   <li>Date 列：SAX 读取器给出的 Date 为 JVM 时区口径；{@code excel.timezone()} 非空时先做
     *       "墙钟重锚"（取本地区墙钟字段、按目标区重建 instant，见 {@link #reanchorDate}）——
     *       重锚在提前返回**之前**执行，Date→Date（主场景）与 Date→String/Long 一致生效；
     *       Date→String 按 {@code excel.datePattern()}（缺省 yyyy-MM-dd HH:mm:ss）格式化。</li>
     *   <li>数值列：SAX 读取器统一给出 Number（整数列 Long、含小数列 Double）。转全部 Number 目标
     *       类型（Integer/Long/Short/Byte 经 BigDecimal 中转的 exact 转换，溢出/精度损失即抛）；
     *       BigDecimal 走 {@code BigDecimal.valueOf(number.doubleValue()).stripTrailingZeros()}，
     *       与"最短字面量"语义一致（123.0 归一为 123）。</li>
     *   <li>字符串列：trim；String→Boolean/枚举/Date/数值按常见解析。</li>
     * </ul>
     *
     * @param field     目标字段
     * @param cellValue 单元格值
     * @param excel     注解（timezone/datePattern 来源）
     * @return 转换后的值
     */
    private Object valueConvert(Field field,Object cellValue,Excel excel){
        // 基本类型字段（int/double/boolean…）按包装类型参与转换：SAX 给出的永远是包装型/NULL，
        // 不归一则在 isAssignableFrom 判定与 Number 分派两处均落空（Long 直接回写 int 字段即绑定失败）
        Class<?> type = wrapPrimitive(field.getType());
        if(cellValue == null){
            return null;
        }
        // Date 列：timezone 墙钟重锚必须在提前返回之前——Date→Date 否则被 isAssignableFrom 短路，
        // 重锚永远走不到（只对 Date→String/Long 生效）
        if(cellValue instanceof Date && StrUtil.isNotBlank(excel.timezone())){
            cellValue = reanchorDate((Date) cellValue, excel.timezone());
        }
        // String 目标不提前返回：必须经过下方 trim（Excel 文本首尾空格为录入噪声）
        if(!(cellValue instanceof String) && !(cellValue instanceof Boolean) && type.isAssignableFrom(cellValue.getClass())){
            return cellValue;
        }

        // Date 列：已重锚（如配置），此处不再二次重锚
        if(cellValue instanceof Date){
            Date date = (Date) cellValue;
            if(String.class.isAssignableFrom(type)){
                return StrUtil.isNotBlank(excel.datePattern())
                        ? DateUtil.format(date, excel.datePattern())
                        : DateUtil.formatDateTime(date);
            } else if(Long.class.isAssignableFrom(type)){
                return date.getTime();
            }
            return date;
        }

        if(cellValue instanceof Boolean){
            if (String.class.isAssignableFrom(type)) {
                return String.valueOf(cellValue);
            }
            return cellValue;   // 非 String 目标：Boolean 原样（包装判定已覆盖 boolean 基本型）
        }

        if(Number.class.isAssignableFrom(cellValue.getClass())){
            if(String.class.isAssignableFrom(type)){
                return String.valueOf(cellValue);
            } else if (BigDecimal.class.isAssignableFrom(type)){
                return toBigDecimal((Number) cellValue);
            } else if (BigInteger.class.isAssignableFrom(type)){
                return toBigDecimal((Number) cellValue).toBigIntegerExact();
            } else if (Number.class.isAssignableFrom(type)){
                // 目标类型本也是 Number 包装型：经 BigDecimal 精确转换（溢出/精度损失即抛）
                return convertNumber(toBigDecimal((Number) cellValue), (Class<? extends Number>) type);
            }
        } else if(cellValue instanceof String){
            String text = ((String) cellValue).trim();
            if(Date.class.isAssignableFrom(type)){
                return StrUtil.isBlank(text) ? null : DateUtil.parse(text);
            } else if (Boolean.class.isAssignableFrom(type)) {
                if ("true".equalsIgnoreCase(text)) return Boolean.TRUE;
                if ("false".equalsIgnoreCase(text)) return Boolean.FALSE;
                return cellValue;   // 非布尔文本原样返回，由 setFieldValue 抛出（可诊断）
            } else if (Number.class.isAssignableFrom(type)) {
                if (StrUtil.isBlank(text)) return null;
                try {
                    return convertNumber(new BigDecimal(text), (Class<? extends Number>) type);
                } catch (NumberFormatException e) {
                    throw new ExcelException("数值解析失败：" + text + " → " + type.getSimpleName(), e);
                }
            } else if (BigDecimal.class.isAssignableFrom(type)){
                return StrUtil.isBlank(text) ? null : new BigDecimal(text);
            } else if (BigInteger.class.isAssignableFrom(type)){
                return StrUtil.isBlank(text) ? null : new BigInteger(text);
            } else if (type.isEnum()){
                return StrUtil.isBlank(text) ? null
                        : Enum.valueOf(((Class<? extends Enum<?>>) type).asSubclass(Enum.class), text);
            }
            // String 目标：统一 trim（Excel 文本首尾空格为录入噪声，与 exceljs 口径一致）
            return text;
        }
        return cellValue;
    }

    /** 基本类型 → 包装类型（其余原样返回）。 */
    private static Class<?> wrapPrimitive(Class<?> type) {
        if (!type.isPrimitive()) {
            return type;
        }
        if (type == int.class) return Integer.class;
        if (type == long.class) return Long.class;
        if (type == short.class) return Short.class;
        if (type == byte.class) return Byte.class;
        if (type == double.class) return Double.class;
        if (type == float.class) return Float.class;
        if (type == boolean.class) return Boolean.class;
        if (type == char.class) return Character.class;
        return type;   // void
    }

    /**
     * Number → BigDecimal（最短字面量语义）：{@code BigDecimal.valueOf(number.doubleValue())}
     * 内部走 {@code new BigDecimal(Double.toString(d))}（JDK 17 为最短字面量表示），
     * 再 {@code stripTrailingZeros()} 归一尾零（123.0 → 123）。
     */
    private BigDecimal toBigDecimal(Number number) {
        return BigDecimal.valueOf(number.doubleValue()).stripTrailingZeros();
    }

    /** BigDecimal → 目标 Number 类型（exact 转换：溢出/精度损失即抛，不静默截断）。 */
    private Number convertNumber(BigDecimal value, Class<? extends Number> targetType) {
        if (targetType == Integer.class) return value.intValueExact();
        if (targetType == Long.class) return value.longValueExact();
        if (targetType == Short.class) return value.shortValueExact();
        if (targetType == Byte.class) return value.byteValueExact();
        if (targetType == Double.class) return value.doubleValue();
        if (targetType == Float.class) return value.floatValue();
        return value;   // 未知 Number 子类：原样交由 setFieldValue 处理（可诊断）
    }

    /**
     * 墙钟重锚：取 date 在 JVM 默认时区的墙钟字段，按目标时区重建同一墙钟的 instant。
     * timezone="UTC" 时 JVM 为 GMT+8 的 2026-01-01 00:00:00 → 2026-01-01T00:00Z（exceljs 同口径）。
     */
    private Date reanchorDate(Date date, String timezone) {
        ZoneId targetZone = ZoneId.of(timezone);   // 非法名直接抛，fail-fast
        LocalDateTime wall = LocalDateTime.ofInstant(date.toInstant(), ZoneId.systemDefault());
        return new DateTime(wall.atZone(targetZone).toInstant().toEpochMilli());
    }

    /**
     * 行对象列表校验：参数同时标注 {@code @Valid} 时逐行做 Bean Validation（错误聚合抛出）。
     * <p>逐行校验（而非对 List 整体 validate）的原因：Bean Validation 不会自动级联集合元素，
     * 整体校验对 {@code @NotNull} 等元素约束是空操作；{@code ExcelRow<T>} 形态取内层业务对象校验，
     * 错误消息带 Excel 行号前缀。
     */
    private void validateIfAnnotated(MethodParameter parameter, WebDataBinderFactory webDataBinderFactory,
                                     NativeWebRequest webRequest, List<Object> vos) throws Exception {
        if (webDataBinderFactory == null || !parameter.hasParameterAnnotation(Valid.class)) {
            return;
        }
        // objectName 不能为空：未带 -parameters 编译时 getParameterName() 为 null，用固定名兜底
        String baseName = StrUtil.blankToDefault(parameter.getParameterName(), "excelList");
        List<String> messages = new ArrayList<>();
        for (int i = 0; i < vos.size(); i++) {
            Object vo = vos.get(i);
            boolean wrapped = vo instanceof ExcelRow;
            Object target = wrapped ? ((ExcelRow<?>) vo).getData() : vo;
            if (target == null) {
                continue;
            }
            DataBinder binder = webDataBinderFactory.createBinder(webRequest, target, baseName + "[" + i + "]");
            binder.validate();
            Errors errors = binder.getBindingResult();
            if (errors.hasErrors()) {
                String prefix = wrapped ? "行 " + ((ExcelRow<?>) vo).getRowNum() + "：" : "";
                messages.add(prefix + errors.getAllErrors().stream()
                        .map(err -> err.getDefaultMessage())
                        .collect(java.util.stream.Collectors.joining("，")));
            }
        }
        if (!messages.isEmpty()) {
            // 校验错误聚合抛出：与"整单抛"语义一致
            throw new ExcelException("数据校验不通过：" + String.join("；", messages));
        }
    }

    /**
     * 解析绑定目标：{@code List<T>} 或 {@code List<ExcelRow<T>>}（后者包一层行号）。
     */
    private BindingTarget resolveBindingTarget(MethodParameter parameter) {
        Type actualType = getActualType(parameter);
        if (actualType instanceof ParameterizedType) {
            ParameterizedType parameterized = (ParameterizedType) actualType;
            Type raw = parameterized.getRawType();
            if (raw instanceof Class && ExcelRow.class.isAssignableFrom((Class<?>) raw)) {
                Type[] args = parameterized.getActualTypeArguments();
                if (args.length != 1) {
                    throw new ExcelException("ExcelRow 需且仅需一个业务对象泛型：List<ExcelRow<业务对象>>（实际："
                            + actualType.getTypeName() + "）");
                }
                if (!(args[0] instanceof Class)) {
                    // 内层必须是具体业务类：单元格按字段列绑定方式写字段，Map/通配符/泛型嵌套没有列→键的映射依据
                    throw new ExcelException("ExcelRow 的内层类型需为具体业务类（按列绑定字段），"
                            + "不支持 Map/通配符/泛型嵌套（实际：" + actualType.getTypeName() + "）");
                }
                Class<?> inner = (Class<?>) args[0];
                assertInstantiable(inner);
                return new BindingTarget(inner, true);
            }
        }
        // 原始写法 List<ExcelRow>（内层未带业务泛型）：若当普通行类型处理，单元格会被绑进包装对象本身
        if (actualType instanceof Class && ExcelRow.class.isAssignableFrom((Class<?>) actualType)) {
            throw new ExcelException("ExcelRow 未带业务对象泛型：应为 List<ExcelRow<业务对象>>，"
                    + "当前声明会把单元格写进包装对象本身（data/rowNum 字段）");
        }
        if (!(actualType instanceof Class)) {
            throw new ExcelException("业务数据类型声明不规范：应为 List<业务对象> 或 List<ExcelRow<业务对象>>（实际："
                    + (actualType == null ? "原始 List，未声明泛型" : actualType.getTypeName()) + "）");
        }
        Class<?> rowClass = (Class<?>) actualType;
        assertInstantiable(rowClass);
        return new BindingTarget(rowClass, false);
    }

    /**
     * 行类型必须可实例化：具体类、非集合/Map、有无参构造器。**声明期**校验（空文件也报），
     * 避免"文件里没有数据行就静默返回空列表、有数据行才报错"的不一致。
     */
    private static void assertInstantiable(Class<?> rowClass) {
        if (Collection.class.isAssignableFrom(rowClass) || Map.class.isAssignableFrom(rowClass)) {
            throw new ExcelException("行类型需为具体业务类，不支持集合/Map（按列绑定字段）：" + rowClass.getName());
        }
        if (rowClass.isInterface() || Modifier.isAbstract(rowClass.getModifiers())) {
            throw new ExcelException("行类型无法实例化（需为具体类）：" + rowClass.getName());
        }
        try {
            rowClass.getDeclaredConstructor();
        } catch (NoSuchMethodException e) {
            throw new ExcelException("行类型需有无参构造器：" + rowClass.getName());
        }
    }

    /**
     * 获取
     * @param parameter
     * @return
     */
    private Type getActualType(MethodParameter parameter){
        //解析泛型声明类
        Type genericParameterType = parameter.getGenericParameterType();
        Type actualType = null;
        if(ParameterizedType.class.isAssignableFrom(genericParameterType.getClass())) {
            Type[] actualTypeArguments = ((ParameterizedType)genericParameterType).getActualTypeArguments();
            if(actualTypeArguments.length!=1) {
                throw new RuntimeException("业务数据类型声明不规范！");
            }else {
                actualType = actualTypeArguments[0];
            }
        }

        return actualType;
    }

    /** 一行原始数据：视觉行号（1 基）+ 单元格列表。 */
    private static final class RowData {
        private final int rowNum;
        private final List<Object> cells;

        private RowData(int rowNum, List<Object> cells) {
            this.rowNum = rowNum;
            this.cells = cells;
        }
    }

    /** 列绑定计划：字段 → 0 基列号；firstDataRow 为数据行起点（0 基视觉行号）。 */
    private static final class ColumnPlan {
        private final List<Field> fields;
        private final Map<Field, Integer> columns;
        private final int firstDataRow;

        private ColumnPlan(List<Field> fields, Map<Field, Integer> columns, int firstDataRow) {
            this.fields = fields;
            this.columns = columns;
            this.firstDataRow = firstDataRow;
        }
    }

    /** 绑定目标：行对象类型 + 是否需要 ExcelRow 包装（List<ExcelRow<T>> 形态）。 */
    private static final class BindingTarget {
        private final Class<?> rowClass;
        private final boolean wrapped;

        private BindingTarget(Class<?> rowClass, boolean wrapped) {
            this.rowClass = rowClass;
            this.wrapped = wrapped;
        }

        /** 按声明形态产出最终元素（wrapped 时附带行号）。 */
        private Object wrap(Object row, int rowNum) {
            return wrapped ? new ExcelRow<>(row, rowNum) : row;
        }
    }
}
