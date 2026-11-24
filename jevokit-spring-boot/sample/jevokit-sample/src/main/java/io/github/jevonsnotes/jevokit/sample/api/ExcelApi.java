package io.github.jevonsnotes.jevokit.sample.api;

import cn.hutool.core.lang.Assert;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import io.github.jevonsnotes.jevokit.core.annotation.Excel;
import io.github.jevonsnotes.jevokit.core.exception.ExcelException;
import io.github.jevonsnotes.jevokit.core.lang.ApiResponse;
import io.github.jevonsnotes.jevokit.sample.vo.ExcelVo;

import jakarta.validation.Valid;
import java.util.List;

 /**
 * excel 导入演示端点（/excel/importExcel）：@Excel List&lt;ExcelVo&gt; 入参直接绑定
 * multipart 上传（支持多文件、按 sheet/ignoreRows 区分），无需手写解析。
 */
@Slf4j
@RestController
@RequestMapping("excel")
public class ExcelApi {


    @RequestMapping("importExcel")
    /**
    * @Excel 双文件绑定演示：file1 取第一个 sheet、file2 取第二个 sheet，均忽略首行表头。
    * file1 附加 @Valid：ExcelVo 的 @NotNull 随绑定生效（Spring Boot 自带校验器时）。
    * @param file1 第一个上传文件的行集合
    * @param file2 第二个上传文件的行集合
    * @return 统一响应（断言 file1 非空）
    */
    public ApiResponse importExcel(
            @Excel(ignoreRows = 1) @Valid List<ExcelVo> file1,
            @Excel(ignoreRows = 1,sheet = 1) List<ExcelVo> file2){
        Assert.isTrue(!file1.isEmpty());
        return ApiResponse.ok("success");
    }

    @RequestMapping("importExcelGuarded")
    /**
    * 声明式上传防护演示：@Excel(maxSize/accept) 由 ExcelResolver 在解析前按
    * ExcelUploadGuard 做扩展名 / MIME / 大小三层校验（演示规则：单文件 ≤ 5MB、仅 xlsx），
    * 业务代码零改动。试法：Postman 传一个改名为 .txt 的表格、或 >5MB 的 xlsx、
    * 或 Content-Type 为 text/html 的 part，均返回 status=-1。
    * @param file1 上传文件（part 名 file1）
    * @return 统一响应（携带解析行数）
    */
    public ApiResponse importExcelGuarded(
            @Excel(ignoreRows = 1, maxSize = "5MB", accept = "xlsx") @Valid List<ExcelVo> file1){
        return ApiResponse.ok("rows=" + file1.size());
    }

    @ExceptionHandler(ExcelException.class)
    /**
    * Excel 导入异常 → 统一错误响应：上传防护拒绝（扩展名/MIME/大小）与解析失败
    * （带行级定位：e.getRowIndex()/getColumnIndex()/getFieldName()/getCellValue()）都走这里。
    * @param e Excel 异常
    * @return 失败响应（status=-1，message 为异常消息）
    */
    public ApiResponse excelExceptionHandler(ExcelException e){
        log.warn("excel import rejected: row[{}] col[{}] field[{}] value[{}] : {}",
                e.getRowIndex(), e.getColumnIndex(), e.getFieldName(), e.getCellValue(), e.getMessage());
        return ApiResponse.fail(e.getMessage());
    }

}
