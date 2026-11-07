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
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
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

    /** 业务异常：直接把可读信息返回前端，并透传可识别的业务错误码（默认 500） */
    @ExceptionHandler(BizException.class)
    public Result<Void> handleBiz(BizException e) {
        return Result.error(e.getCode(), e.getMessage());
    }

    /**
     * 角色不满足（已登录但无权访问）：返回 403 语义，与内部告警鉴权拒绝保持一致。
     * 区别于 BusinessException 的 500：此处是「身份合法但权限不足」，应明确为 403。
     */
    @ExceptionHandler(ForbiddenException.class)
    public Result<Void> handleForbidden(ForbiddenException e) {
        return Result.error(403, e.getMessage());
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
     *
     * <p>对外只给通用提示：Jackson 的原始消息里带实体类名、字段路径甚至取值片段
     * （如 {@code Cannot deserialize value of type `java.lang.Integer` from String "abc"}），
     * 属于内部实现细节，只写日志不外泄。</p>
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public Result<Void> handleUnreadable(HttpMessageNotReadableException e) {
        Throwable root = e.getMostSpecificCause();
        log.warn("请求体解析失败：{}", root == null ? e.getMessage() : root.getMessage());
        return Result.error(400, "请求体格式错误，请检查 JSON 语法与字段类型");
    }

    /** 路径/查询参数类型不匹配（如 /api/orders/abc）：同样按 400 处理；不回显原始值，避免反射内容进日志/文案 */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public Result<Void> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        return Result.error(400, "参数 " + e.getName() + " 类型不匹配");
    }

    /** 数据库约束（列超长、非空、唯一键冲突等）：属于入参问题，返回 400 而非「系统繁忙」 */
    @ExceptionHandler(org.springframework.dao.DataIntegrityViolationException.class)
    public Result<Void> handleDataIntegrity(org.springframework.dao.DataIntegrityViolationException e) {
        Throwable root = e.getMostSpecificCause();
        log.warn("数据完整性校验失败：{}", root == null ? e.getMessage() : root.getMessage());
        return Result.error(400, "提交内容超出长度限制或格式不合法");
    }

    /** 必填查询参数缺失（如 /api/products/search-suggest 不带 keyword）：400 而非「系统繁忙」500 */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public Result<Void> handleMissingParam(MissingServletRequestParameterException e) {
        return Result.error(400, "缺少必要参数：" + e.getParameterName());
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

    /** 路径存在但 HTTP 方法不支持：明确 405，避免被兜底成 500「系统繁忙」 */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<Result<Void>> handleMethodNotSupported(HttpRequestMethodNotSupportedException e) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Result.error(405, "请求方法不支持：" + e.getMethod()));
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
