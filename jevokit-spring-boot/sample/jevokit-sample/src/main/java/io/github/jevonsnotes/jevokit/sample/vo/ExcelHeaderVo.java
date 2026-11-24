package io.github.jevonsnotes.jevokit.sample.vo;

import lombok.Data;
import io.github.jevonsnotes.jevokit.core.annotation.ExcelField;

import java.io.Serializable;

 /**
 * excel 表头名匹配示例行对象：@ExcelField(name) 按表头行文本绑定（与字段声明顺序无关），
 * 与 ExcelApi 的 /excel/importExcelByName（headerIndex=1 多行表头）配套。
 */
@Data
public class ExcelHeaderVo implements Serializable {

    @ExcelField(name = "policyNo")
    private String policyNo;

    @ExcelField(name = "pkey")
    private int pkey;

    @ExcelField(name = "handlerCode")
    private String handlerCode;
}
