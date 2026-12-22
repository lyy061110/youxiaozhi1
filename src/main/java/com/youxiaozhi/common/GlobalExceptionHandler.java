package com.youxiaozhi.common;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.NoSuchElementException;

/**
 * 全局异常 → 契约错误体 {code,message,data:null,traceId} + 正确的 HTTP 状态码。
 * 状态码映射：40100→401、40300→403、40400→404、40900→409、41300→413、42900→429、
 * 50310/50330→503、40000→400、其它→500（与 ErrorResponseWriter.statusFor 同一规则）。
 * 500 兜底 code=50000（契约错误码表外），message「系统错误」，绝不返回 code=0。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /** 契约错误码表没有 50000，兜底专用：内部错误，不向客户端泄漏细节。 */
    public static final int CODE_INTERNAL = 50000;

    private static ResponseEntity<ApiResponse<Void>> error(int code, String message) {
        return ResponseEntity.status(ErrorResponseWriter.statusFor(code))
                .body(ApiResponse.error(code, message));
    }

    @ExceptionHandler(BizException.class)
    public ResponseEntity<ApiResponse<Void>> handleBiz(BizException ex) {
        if (ex.getCode() >= 50000) {
            log.warn("业务异常 code={}: {}", ex.getCode(), ex.getMessage());
        }
        return error(ex.getCode(), ex.getMessage());
    }

    /** 参数校验失败（@Valid / 绑定错误；MethodArgumentNotValidException 是 BindException 子类）→ 40000。 */
    @ExceptionHandler(org.springframework.validation.BindException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidation(org.springframework.validation.BindException ex) {
        String message = "参数校验失败";
        if (ex.getBindingResult().getFieldError() != null) {
            var err = ex.getBindingResult().getFieldError();
            message = err.getField() + " " + err.getDefaultMessage();
        }
        return error(40000, message);
    }

    /** 请求体不可读 → 40000。异常细节（可能含 Jackson 类名/字段结构）只写服务端日志，不回显客户端。 */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleUnreadableBody(HttpMessageNotReadableException ex,
                                                                  HttpServletRequest request) {
        log.warn("请求体无法解析 {} {}: {}", request.getMethod(), request.getRequestURI(), ex.getMessage());
        return error(40000, "请求体格式错误");
    }

    /** 路径/查询参数类型不匹配 → 40000（只回显参数名，不回显解析器内部信息）。 */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException ex,
                                                                HttpServletRequest request) {
        log.warn("参数类型不匹配 {} {}: {}", request.getMethod(), request.getRequestURI(), ex.getMessage());
        return error(40000, "参数格式错误：" + ex.getName());
    }

    /** 请求方法不支持 → 40000（统一文案，不回显异常信息）。 */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex,
                                                                      HttpServletRequest request) {
        log.warn("请求方法不支持 {} {}: {}", request.getMethod(), request.getRequestURI(), ex.getMessage());
        return error(40000, "请求方法不支持");
    }

    /** 不支持的 Content-Type（如 JSON 接口传 text/plain）→ 40000；此前会落进 50000 兜底。 */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleUnsupportedMediaType(HttpMediaTypeNotSupportedException ex,
                                                                        HttpServletRequest request) {
        log.warn("不支持的 Content-Type {} {}: {}", request.getMethod(), request.getRequestURI(), ex.getMessage());
        return error(40000, "不支持的 Content-Type");
    }

    /** 上传超限（20MB）→ 41300。 */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Void>> handleTooLarge(MaxUploadSizeExceededException ex) {
        return error(41300, "文件超过 20MB 或类型不允许");
    }

    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<ApiResponse<Void>> handleNotFound(NoSuchElementException ex) {
        return error(40400, ex.getMessage() == null ? "资源不存在" : ex.getMessage());
    }

    /** 状态机非法流转 / 资源冲突 → 40900。 */
    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<ApiResponse<Void>> handleConflict(IllegalStateException ex) {
        return error(40900, ex.getMessage() == null ? "状态冲突" : ex.getMessage());
    }

    @ExceptionHandler({NoHandlerFoundException.class, NoResourceFoundException.class})
    public ResponseEntity<ApiResponse<Void>> handleNoHandler(Exception ex, HttpServletRequest request) {
        return error(40400, "接口不存在: " + request.getMethod() + " " + request.getRequestURI());
    }

    /**
     * 缺少必填查询参数（如 GET /api/knowledge/documents?page= 缺类型参数）或 multipart part
     * （如上传接口没带 file 字段）→ 40000；此前会落进 50000 兜底。
     */
    @ExceptionHandler({MissingServletRequestParameterException.class,
            MissingServletRequestPartException.class})
    public ResponseEntity<ApiResponse<Void>> handleMissingParameter(Exception ex, HttpServletRequest request) {
        log.warn("缺少必填参数 {} {}: {}", request.getMethod(), request.getRequestURI(), ex.getMessage());
        return error(40000, "缺少必填参数");
    }

    /** 方法参数约束校验失败（@Validated + 参数上的约束注解）→ 40000；此前会落进 50000 兜底。 */
    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleConstraintViolation(ConstraintViolationException ex,
                                                                       HttpServletRequest request) {
        log.warn("参数校验失败 {} {}: {}", request.getMethod(), request.getRequestURI(), ex.getMessage());
        return error(40000, "参数校验失败");
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnknown(Exception ex, HttpServletRequest request) {
        log.error("未处理异常 {} {}", request.getMethod(), request.getRequestURI(), ex);
        return error(CODE_INTERNAL, "系统错误");
    }
}
