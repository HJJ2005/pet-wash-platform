package com.hjj.petwash.seckill.exception;

import lombok.Getter;

/**
 * 秒杀业务异常。
 *
 * 带 HTTP 语义的错误码，和 order 服务的 BusinessException 一个思路：
 * 错误码决定前端怎么反应，不是随便填的。
 *   409 已抢过 -> 不要重试，提示「每人限一张」
 *   429 太频繁 -> 稍后重试
 *   403 活动未开始/已结束 -> 不要重试，展示时间
 *   503 售罄/未预热 -> 提示「抢光了」
 */
@Getter
public class SeckillException extends RuntimeException {

    private final int code;

    public SeckillException(int code, String message) {
        super(message);
        this.code = code;
    }
}
