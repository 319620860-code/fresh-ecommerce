package com.fresh.common;

import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * 全局异常处理：把业务异常、参数校验异常、未知异常统一转成 Result。
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** 业务异常：直接把可读信息返回前端 */
    @ExceptionHandler(BizException.class)
    public Result<Void> handleBiz(BizException e) {
        return Result.error(e.getMessage());
    }

    /** @Valid 参数校验失败：取第一个字段的错误提示 */
    @ExceptionHandler({MethodArgumentNotValidException.class, BindException.class})
    public Result<Void> handleValidation(Exception e) {
        String message = "参数校验失败";
        if (e instanceof MethodArgumentNotValidException ex && ex.getBindingResult().getFieldError() != null) {
            message = ex.getBindingResult().getFieldError().getDefaultMessage();
        } else if (e instanceof BindException ex) {
            FieldError fieldError = ex.getBindingResult().getFieldError();
            if (fieldError != null) {
                message = fieldError.getDefaultMessage();
            }
        }
        return Result.error(message);
    }

    /**
     * 请求体无法解析（JSON 语法错误、字段类型不匹配）：属于调用方入参问题，
     * 返回 400 语义而非「系统繁忙」500，便于外部对接方定位。
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public Result<Void> handleUnreadable(HttpMessageNotReadableException e) {
        Throwable root = e.getMostSpecificCause();
        String detail = root == null ? null : root.getMessage();
        if (detail != null) {
            // Jackson 会在消息尾部追加 "at [Source: ...]"，对外无意义，截到此处
            int at = detail.indexOf(" at [Source");
            if (at > 0) {
                detail = detail.substring(0, at);
            }
            detail = detail.replaceAll("\\s+", " ").trim();
            if (detail.length() > 160) {
                detail = detail.substring(0, 160) + "...";
            }
        }
        log.warn("请求体解析失败：{}", detail);
        return Result.error(400, detail == null || detail.isEmpty()
                ? "请求体格式错误，请检查 JSON 与字段类型"
                : "请求体格式错误：" + detail);
    }

    /** 路径/查询参数类型不匹配（如 /api/orders/abc）：同样按 400 处理 */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public Result<Void> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        return Result.error(400, "参数 " + e.getName() + " 类型不匹配：" + e.getValue());
    }

    /**
     * 未知接口 / 静态资源不存在：
     *  - 非 /api 且不含文件后缀的路径视为前端页面路由（history 模式），回退到首页交给 vue-router；
     *  - 其余（/api 未知接口、缺失的静态资源文件）明确返回 404，避免被当成系统错误。
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<?> handleNoResource(NoResourceFoundException e, HttpServletRequest request) {
        String path = request.getRequestURI();
        if (path != null && !path.startsWith("/api") && !path.contains(".")) {
            return ResponseEntity.ok()
                    .contentType(MediaType.TEXT_HTML)
                    .body(readIndexHtml());
        }
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Result.error(404, "接口不存在：" + e.getResourcePath()));
    }

    private String readIndexHtml() {
        try (InputStream in = getClass().getResourceAsStream("/static/index.html")) {
            if (in == null) {
                return "<html><body>Fresh E-commerce</body></html>";
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception ex) {
            return "<html><body>Fresh E-commerce</body></html>";
        }
    }

    /** 未知异常：记录日志，返回通用提示，避免把堆栈暴露给前端 */
    @ExceptionHandler(Exception.class)
    public Result<Void> handleUnknown(Exception e) {
        log.error("系统异常", e);
        return Result.error("系统繁忙，请稍后重试");
    }
}
