package io.github.jevonsnotes.jevokit.core.exception;

/**
 * Excel 处理异常：Excel 导入/导出、注解解析（{@code @Excel}）等场景失败时抛出的运行时异常。
 * <p>各构造器语义与 RuntimeException 标准构造器一致（下方方法注释为 JDK 契约原文，保留作参照）。
 */
public class ExcelException extends RuntimeException{

    /** 定位信息：行号（1 基，Excel 视觉行号）；-1 表示未定位（非行级错误）。 */
    private final int rowIndex;
    /** 定位信息：列号（1 基）；-1 表示未定位。 */
    private final int columnIndex;
    /** 定位信息：目标字段名；null 表示未定位。 */
    private final String fieldName;
    /** 定位信息：触发失败的单元格原值（toString 截断表示）。 */
    private final String cellValue;
    /**
     * Constructs a new runtime exception with {@code null} as its
     * detail message.  The cause is not initialized, and may subsequently be
     * initialized by a call to {@link #initCause}.
     */
    public ExcelException() {
        super();
        this.rowIndex = -1;
        this.columnIndex = -1;
        this.fieldName = null;
        this.cellValue = null;
    }

    /**
     * Constructs a new runtime exception with the specified detail message.
     * The cause is not initialized, and may subsequently be initialized by a
     * call to {@link #initCause}.
     *
     * @param message the detail message. The detail message is saved for
     *                later retrieval by the {@link #getMessage()} method.
     */
    public ExcelException(String message) {
        super(message);
        this.rowIndex = -1;
        this.columnIndex = -1;
        this.fieldName = null;
        this.cellValue = null;
    }

    /**
     * Constructs a new runtime exception with the specified detail message and
     * cause.  <p>Note that the detail message associated with
     * {@code cause} is <i>not</i> automatically incorporated in
     * this runtime exception's detail message.
     *
     * @param message the detail message (which is saved for later retrieval
     *                by the {@link #getMessage()} method).
     * @param cause   the cause (which is saved for later retrieval by the
     *                {@link #getCause()} method).  (A <tt>null</tt> value is
     *                permitted, and indicates that the cause is nonexistent or
     *                unknown.)
     * @since 1.4
     */
    public ExcelException(String message, Throwable cause) {
        super(message, cause);
        this.rowIndex = -1;
        this.columnIndex = -1;
        this.fieldName = null;
        this.cellValue = null;
    }

    /**
     * Constructs a new runtime exception with the specified cause and a
     * detail message of <tt>(cause==null ? null : cause.toString())</tt>
     * (which typically contains the class and detail message of
     * <tt>cause</tt>).  This constructor is useful for runtime exceptions
     * that are little more than wrappers for other throwables.
     *
     * @param cause the cause (which is saved for later retrieval by the
     *              {@link #getCause()} method).  (A <tt>null</tt> value is
     *              permitted, and indicates that the cause is nonexistent or
     *              unknown.)
     * @since 1.4
     */
    public ExcelException(Throwable cause) {
        super(cause);
        this.rowIndex = -1;
        this.columnIndex = -1;
        this.fieldName = null;
        this.cellValue = null;
    }

    /**
     * Constructs a new runtime exception with the specified detail
     * message, cause, suppression enabled or disabled, and writable
     * stack trace enabled or disabled.
     *
     * @param message            the detail message.
     * @param cause              the cause.  (A {@code null} value is permitted,
     *                           and indicates that the cause is nonexistent or unknown.)
     * @param enableSuppression  whether or not suppression is enabled
     *                           or disabled
     * @param writableStackTrace whether or not the stack trace should
     *                           be writable
     * @since 1.7
     */
    protected ExcelException(String message, Throwable cause, boolean enableSuppression, boolean writableStackTrace) {
        super(message, cause, enableSuppression, writableStackTrace);
        this.rowIndex = -1;
        this.columnIndex = -1;
        this.fieldName = null;
        this.cellValue = null;
    }

    /** 带行级定位的构造器（诊断增强：不改"整单抛"语义，仅让错误可直接拼 {row, reason}）。 */
    public ExcelException(String message, int rowIndex, int columnIndex, String fieldName, Object cellValue) {
        super(message);
        this.rowIndex = rowIndex;
        this.columnIndex = columnIndex;
        this.fieldName = fieldName;
        this.cellValue = cellValue == null ? null : String.valueOf(cellValue);
    }


    /** 行号（1 基）；-1 = 未定位。 */
    public int getRowIndex() {
        return rowIndex;
    }

    /** 列号（1 基）；-1 = 未定位。 */
    public int getColumnIndex() {
        return columnIndex;
    }

    /** 目标字段名；null = 未定位。 */
    public String getFieldName() {
        return fieldName;
    }

    /** 触发失败的单元格原值（字符串形态）；null = 无。 */
    public String getCellValue() {
        return cellValue;
    }
}
