package io.github.jevonsnotes.jevokit.sample.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import io.github.jevonsnotes.jevokit.sample.interceptor.ExcelUploadGuardInterceptor;

 /**
 * Excel 上传防护装配演示：把 ExcelUploadGuardInterceptor 挂到需要防护的导入路径
 * （/excel/importExcelGuarded）。业务项目照此一行注册即可复用同一拦截器规则。
 */
@Configuration
public class ExcelUploadGuardConfiguration implements WebMvcConfigurer {

    /**
     * 注册上传防护拦截器（按路径挂载，未挂载的端点行为不变）。
     * @param registry 拦截器注册表
     */
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new ExcelUploadGuardInterceptor())
                .addPathPatterns("/excel/importExcelGuarded");
    }
}
