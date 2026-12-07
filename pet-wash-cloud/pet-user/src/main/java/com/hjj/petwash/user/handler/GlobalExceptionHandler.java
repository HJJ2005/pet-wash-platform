package com.hjj.petwash.user.handler;

import com.hjj.petwash.user.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 用户服务全局异常处理器。
 *
 * 与 order 模块保持同一套 JSON 结构（success / code / message），
 * 这样网关和前端处理各服务返回时不用区分格式。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /**
     * 业务校验失败：登录失败（401）、用户不存在等。
     */
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<Map<String, Object>> handleBusiness(BusinessException e) {
        HttpStatus status = HttpStatus.resolve(e.getCode());
        if (status == null) {
            status = HttpStatus.BAD_REQUEST;
        }
        log.warn("业务校验未通过 code={} message={}", e.getCode(), e.getMessage());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", false);
        result.put("code", e.getCode());
        result.put("message", e.getMessage());
        return ResponseEntity.status(status).body(result);
    }

    /**
     * 请求体不是合法 JSON（少括号、类型对不上等）。
     * 不加这条会落到兜底分支变成 500，其实是调用方的错。
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, Object> handleUnreadable(HttpMessageNotReadableException e) {
        log.warn("请求体解析失败: {}", e.getMessage());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", false);
        result.put("code", 400);
        result.put("message", "请求体格式不正确，需要合法 JSON");
        return result;
    }

    /**
     * 参数类错误：少传参数、类型对不上。
     */
    @ExceptionHandler({MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, Object> handleBadRequest(Exception e) {
        log.warn("请求参数不合法: {}", e.getMessage());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", false);
        result.put("code", 400);
        result.put("message", "请求参数不正确");
        return result;
    }

    /**
     * 兜底：未预期异常，打 error 留堆栈。
     */
    @ExceptionHandler(Exception.class)
    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    public Map<String, Object> handleUnexpected(Exception e) {
        log.error("用户服务出现未预期异常", e);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", false);
        result.put("code", 500);
        result.put("message", "服务内部错误，请稍后重试");
        return result;
    }
}
