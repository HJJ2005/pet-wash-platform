package com.hjj.petwash.order.handler;

import com.hjj.petwash.order.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 全局异常处理器。
 *
 * 为什么需要它：
 *   Sentinel 的 blockHandler / fallback 只覆盖「这一个方法」，
 *   而参数缺失、类型错误、业务校验失败、未预期的程序 bug 不在它们的管辖范围内，
 *   不加这层的话，这些异常会走 Spring 默认错误页，
 *   前端拿到的 JSON 结构和服务正常返回时完全不一样，解析必然失败。
 *
 * 三条原则：
 *   1. 所有异常都返回同一种 JSON 结构（success / code / message）
 *   2. 客户端错误（4xx）不记 error 日志，服务端错误（5xx）必须记并带堆栈
 *   3. 不把异常类名、堆栈返回给客户端，避免泄露实现细节
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /**
     * 业务校验失败：库存不足、重复提交、用户不存在……
     *
     * 关键点是这个方法返回 ResponseEntity 而不是 Map：
     * @ResponseStatus 是编译期写死的，而这里 400 / 409 两种状态码由异常自带，
     * 只能运行时决定。别为了统一写法硬把它改成 409，那样「参数错」就会变成「业务冲突」。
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
     * 唯一键冲突 = 重复提交。
     *
     * 幂等在并发下会有窗口：两个请求同时 countByNumber 都查到 0，
     * 于是都往下走，第二个 INSERT 撞上 uk_number 抛这个异常。
     * 这不是 bug，是设计里的最后一道防线，所以只记 warn。
     */
    @ExceptionHandler(DuplicateKeyException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public Map<String, Object> handleDuplicateKey(DuplicateKeyException e) {
        log.warn("唯一键冲突，判定为重复提交: {}", e.getMessage());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", false);
        result.put("code", 409);
        result.put("message", "这笔下单请求已经处理过，请勿重复提交");
        return result;
    }

    /**
     * 参数类错误：少传参数、参数类型对不上。
     * 这是调用方的问题，不是服务故障，所以只记 warn，不记 error 堆栈。
     *
     * @ResponseStatus 必须有：@RestControllerAdvice 返回 Map 时默认是 HTTP 200，
     * 只把 400 写进 body 会导致 HTTP 语义错乱（网关、监控、前端拦截器都按状态码判断）。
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
     * 兜底：未被 blockHandler / fallback 捕获的异常。
     * 这类异常通常意味着代码有 bug，必须打 error 日志留堆栈。
     */
    @ExceptionHandler(Exception.class)
    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    public Map<String, Object> handleUnexpected(Exception e) {
        log.error("下单服务出现未预期异常", e);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", false);
        result.put("code", 500);
        result.put("message", "服务内部错误，请稍后重试");
        return result;
    }
}
