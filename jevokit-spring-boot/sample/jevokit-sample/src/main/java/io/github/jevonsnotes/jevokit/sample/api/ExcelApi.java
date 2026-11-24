package io.github.jevonsnotes.jevokit.sample.api;

import cn.hutool.core.lang.Assert;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import io.github.jevonsnotes.jevokit.core.annotation.EmptyRows;
import io.github.jevonsnotes.jevokit.core.annotation.Excel;
import io.github.jevonsnotes.jevokit.core.exception.ExcelException;
import io.github.jevonsnotes.jevokit.core.lang.ApiResponse;
import io.github.jevonsnotes.jevokit.excel.vo.ExcelRow;
import io.github.jevonsnotes.jevokit.sample.vo.ExcelHeaderVo;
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

    @RequestMapping("importExcelWithRowNum")
    /**
    * ExcelRow 行号演示：参数声明为 List&lt;ExcelRow&lt;ExcelVo&gt;&gt; 时自动塞入 Excel 视觉行号
    * （1 基，含被 ignoreRows 跳过的表头）；声明为 List&lt;ExcelVo&gt; 则不带行号（其余端点保持不变）。
    * emptyRows 演示显式写法（TRIM_TRAILING 即默认策略：只去掉最后一个有数据的行之后的空行）。
    * @param rows 行对象 + 行号
    * @return 行数与首条数据行号
    */
    public ApiResponse importExcelWithRowNum(
            @Excel(ignoreRows = 1, emptyRows = EmptyRows.TRIM_TRAILING) List<ExcelRow<ExcelVo>> rows){
        String first = rows.isEmpty() ? "-" : String.valueOf(rows.get(0).getRowNum());
        return ApiResponse.ok("rows=" + rows.size() + ", firstRow=" + first);
    }

    @RequestMapping("importExcelByName")
    /**
    * 表头名匹配演示：@ExcelField(name) 按表头行文本绑定（与字段声明顺序无关，见 ExcelHeaderVo——
    * 字段声明顺序与文件列序刻意不同）；headerIndex=1 指定第二行为表头行（多行表头场景：
    * 第一行是分组标题，第二行才是列名），数据行从其后开始。匹配不到表头/表头重复会直接报错。
    * @param rows 行对象 + 行号
    * @return 行数、首条数据行号与 pkey（验证按名绑定）
    */
    public ApiResponse importExcelByName(
            @Excel(headerIndex = 1) List<ExcelRow<ExcelHeaderVo>> rows){
        if (rows.isEmpty()) {
            return ApiResponse.ok("rows=0");
        }
        ExcelHeaderVo first = rows.get(0).getData();
        return ApiResponse.ok("rows=" + rows.size() + ", firstRow=" + rows.get(0).getRowNum()
                + ", pkey=" + first.getPkey());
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
