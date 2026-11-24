package io.github.jevonsnotes.jevokit.excel.vo;

import java.io.Serializable;

/**
 * 带 Excel 行号的行对象包装。
 *
 * <p>Controller 参数声明为 {@code List<ExcelRow<业务对象>>} 时，{@link
 * io.github.jevonsnotes.jevokit.excel.resolver.ExcelResolver} 自动把每一行包装成本类并填充
 * <b>Excel 视觉行号</b>（1 基，与 Excel 左侧行号一致，含被 ignoreRows 跳过后的真实行号）；
 * 声明为 {@code List<业务对象>} 时行为不变（不产生包装）。
 *
 * <p>JSON 入参没有 Excel 行号，{@code rowNum} 取数组序号（1 基）。
 *
 * @param <T> 业务行对象类型
 */
public class ExcelRow<T> implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 业务行对象。 */
    private T data;

    /** Excel 视觉行号（1 基）；JSON 入参为数组序号。 */
    private int rowNum;

    public ExcelRow() {
    }

    public ExcelRow(T data, int rowNum) {
        this.data = data;
        this.rowNum = rowNum;
    }

    public T getData() {
        return data;
    }

    public void setData(T data) {
        this.data = data;
    }

    public int getRowNum() {
        return rowNum;
    }

    public void setRowNum(int rowNum) {
        this.rowNum = rowNum;
    }

    @Override
    public String toString() {
        return "ExcelRow{rowNum=" + rowNum + ", data=" + data + '}';
    }
}
