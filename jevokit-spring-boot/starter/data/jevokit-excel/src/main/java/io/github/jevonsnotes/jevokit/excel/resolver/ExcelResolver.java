package io.github.jevonsnotes.jevokit.excel.resolver;

import cn.hutool.core.collection.CollectionUtil;
import cn.hutool.core.date.DateUtil;
import cn.hutool.core.date.DateTime;
import cn.hutool.core.exceptions.UtilException;
import cn.hutool.core.util.ReflectUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.IOUtils;
import org.springframework.beans.BeanUtils;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import io.github.jevonsnotes.jevokit.core.annotation.Excel;
import io.github.jevonsnotes.jevokit.core.exception.ExcelException;
import io.github.jevonsnotes.jevokit.core.util.FieldUtil;
import io.github.jevonsnotes.jevokit.excel.util.ExcelUploadGuard;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.Part;
import jakarta.validation.Valid;
import java.lang.reflect.Field;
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
    * 解析绑定：multipart 文件按 @BeanField 列序展开为 List&lt;T&gt;，JSON 数组请求体同样绑定；
    * 参数同时标注 {@code @Valid} 时校验随绑定生效（仅注解形态触发）。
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
            Type actualType = getActualType(parameter);
            int firstRowNum = excel.ignoreRows();
            List<?> vos = new ArrayList<>();

            if(request.getContentType().contains(MediaType.APPLICATION_JSON_VALUE)){
                String jsonStr = IOUtils.toString(request.getInputStream(), CHARSET);
                vos = JSONUtil.toList(JSONUtil.parseArray(jsonStr), (Class<? extends Object>) actualType);
                if(vos.size() > firstRowNum){
                    vos = vos.subList(firstRowNum,vos.size());
                } else {
                    vos.clear();
                }
            } else if(request.getContentType().contains(MediaType.MULTIPART_FORM_DATA_VALUE)) {
                List<List<Object>> rows = new ArrayList<>();
                List<Integer> visualRowNumbers = new ArrayList<>();   // Excel 视觉行号（1 基，随行收集供行级定位）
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
                    // 生成的 xlsx 会误读 sharedStrings——静默 0 行，故不用；见 SheetRowReader 类注释）
                    SheetRowReader.read(part.getInputStream(), excel.sheet(), (rowIndex, rowCells) -> {
                        if (rowIndex >= firstRowNum) {
                            rows.add(rowCells);
                            visualRowNumbers.add((int) (rowIndex + 1));
                        }
                    });
                    for (int i = 0; i < rows.size(); i++) {
                        List<Object> row = rows.get(i);
                        int visualRowNum = visualRowNumbers.get(i);
                        int counter = 0;
                        Class<?> clazz = ((Class<?>) actualType);
                        Object o = BeanUtils.instantiateClass(clazz);
                        List<Field> orderDeclaredField = FieldUtil.getOrderDeclaredField((Class<? extends Object>) actualType);
                        for(Field field : orderDeclaredField){
                            if(counter < row.size()){
                                int columnIndex = counter;
                                Object cellValue = row.get(counter++);
                                try {
                                    ReflectUtil.setFieldValue(o,field,valueConvert(field,cellValue,excel));
                                } catch (Exception e) {
                                    log.error("data parse exception : row[{}] col[{}] field[{}] value[{}]",
                                            visualRowNum, columnIndex + 1, field.getName(), cellValue);
                                    // 行级定位：行号为 Excel 视觉行号（1 基）；整单抛语义不变，仅补诊断
                                    throw new ExcelException("解析失败：行 " + visualRowNum + " 列 " + (columnIndex + 1)
                                            + " 字段[" + field.getName() + "] 值[" + cellValue + "] 转 "
                                            + field.getType().getSimpleName() + " 失败：" + e.getMessage(),
                                            visualRowNum, columnIndex + 1, field.getName(), cellValue);
                                }
                            }
                        }
                        CollectionUtil.addAll(vos,o);
                    }
                }
            } else {
                throw new ExcelException("unsupported contentType: "+request.getContentType()+"! Allowed is "+ MediaType.APPLICATION_JSON_VALUE +" and "+MediaType.MULTIPART_FORM_DATA_VALUE+".");
            }
            // 校验随绑定生效：参数同时标注 @Valid 时触发 Bean Validation（仅注解形态，不破坏现状）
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
     * 值转换。
     * <p>语义要点：
     * <ul>
     *   <li>Date 列：SAX 读取器给出的 Date 为 JVM 时区口径；{@code excel.timezone()} 非空时先做
     *       "墙钟重锚"（取本地区墙钟字段、按目标区重建 instant，见 {@link #reanchorDate}），下游
     *       String/Long 转换均基于重锚后的时刻；Date→String 按 {@code excel.datePattern()}（缺省
     *       yyyy-MM-dd HH:mm:ss）格式化。</li>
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
        // String 目标不提前返回：必须经过下方 trim（Excel 文本首尾空格为录入噪声）
        if(!(cellValue instanceof String) && !(cellValue instanceof Boolean) && type.isAssignableFrom(cellValue.getClass())){
            return cellValue;
        }

        // Date 列：timezone 墙钟重锚（重锚后 instant 的墙钟字段按目标区表达）
        if(cellValue instanceof Date){
            Date date = StrUtil.isNotBlank(excel.timezone())
                    ? reanchorDate((Date) cellValue, excel.timezone()) : (Date) cellValue;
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

    /** 行对象列表校验：参数同时标注 {@code @Valid} 时按 Bean Validation 校验（错误聚合抛出）。 */
    private void validateIfAnnotated(MethodParameter parameter, WebDataBinderFactory webDataBinderFactory,
                                     NativeWebRequest webRequest, Object vos) throws Exception {
        if (webDataBinderFactory == null || !parameter.hasParameterAnnotation(Valid.class)) {
            return;
        }
        // objectName 不能为空：未带 -parameters 编译时 getParameterName() 为 null，用固定名兜底
        String objectName = StrUtil.blankToDefault(parameter.getParameterName(), "excelList");
        org.springframework.validation.DataBinder binder =
                webDataBinderFactory.createBinder(webRequest, vos, objectName);
        binder.validate();
        BindingResult bindingResult = binder.getBindingResult();
        // 校验错误聚合抛出：与"整单抛"语义一致，错误消息为各字段校验提示拼接
        if (bindingResult.hasErrors()) {
            String msg = bindingResult.getAllErrors().stream()
                    .map(err -> err.getDefaultMessage())
                    .collect(java.util.stream.Collectors.joining("； "));
            throw new ExcelException("数据校验不通过：" + msg);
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
}
