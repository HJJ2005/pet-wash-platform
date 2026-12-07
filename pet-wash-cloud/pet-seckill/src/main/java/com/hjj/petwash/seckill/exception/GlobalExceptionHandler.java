package com.hjj.petwash.seckill.exception;

import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import javax.servlet.http.HttpServletResponse;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 全局异常处理：把 SeckillException 的 code 变成真正的 HTTP 状态码。
 *
 * 为什么错误码要区分得这么细：
 *   前端拿到 503「已售罄」应该停止请求并展示结果；
 *   前端拿到 429「太频繁」应该退避后重试；
 *   前端拿到 409「已抢过」应该直接跳转到「我的券」。
 *   三者混成一个 500，用户只会看到「系统错误」。
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(SeckillException.class)
    public Map<String, Object> handleSeckill(SeckillException e, HttpServletResponse response) {
        response.setStatus(e.getCode());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("code", e.getCode());
        body.put("message", e.getMessage());
        return body;
    }

    /**
     * 参数缺失（含「参数存在但转换后为 null」，例如 userId= ）。
     *
     * 这类错误如果落到下面的兜底分支，用户看到的是「服务繁忙」，
     * 完全不知道该干什么；实际原因往往是前端本地登录态残缺、
     * 带了个空的 userId 出来。这里直接给出可执行的提示。
     */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public Map<String, Object> handleMissingParam(MissingServletRequestParameterException e,
                                                  HttpServletResponse response) {
        response.setStatus(400);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("code", 400);
        body.put("message", "缺少必要参数 " + e.getParameterName() + "，请重新登录后再试");
        return body;
    }

    @ExceptionHandler(Exception.class)
    public Map<String, Object> handleOther(Exception e, HttpServletResponse response) {
        // 兜底：不把堆栈暴露给前端，但日志里要有
        log.error("秒杀服务未预期异常", e);
        response.setStatus(500);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("code", 500);
        body.put("message", "服务繁忙，请稍后重试");
        return body;
    }
}
