package io.github.jevonsnotes.jevokit.sample.vo;

import lombok.Data;
import io.github.jevonsnotes.jevokit.core.annotation.ExcelField;

import jakarta.validation.constraints.NotNull;
import java.io.Serializable;
import java.util.Date;

 /**
 * excel 导入示例行对象：@ExcelField(order) 声明列序，@NotNull 演示导入校验，
 * 与 ExcelApi 的 @Excel 绑定配套。
 */
@Data
public class ExcelVo implements Serializable {
    @NotNull(message = "pkey不能为空")
    @ExcelField(order = 1)
    private int pkey;
    @ExcelField(order = 3)
    private String policyNo;
    @ExcelField(order = 2)
    private String handlerCode;
    @ExcelField(order = 4)
    @NotNull
    private Date date;

}
