package com.hjj.petwash.order.exception;

/**
 * 业务校验失败异常（可预期失败，不是程序 bug）。
 *
 * 为什么要单独定义一个类型，而不是直接 throw RuntimeException：
 *   1. Sentinel 的 fallback 只该兜「下游不稳定」这类技术故障，
 *      业务失败（库存不足、重复提交）必须能被区分出来，
 *      否则用户看到的是 500「服务内部错误」，语义完全错了。
 *      配合 @SentinelResource(exceptionsToIgnore = BusinessException.class) 使用。
 *   2. 全局异常处理器按 code 决定 HTTP 状态码，前端据此区分是
 *      参数错（400）、业务冲突（409）还是真的服务故障（500）。
 *
 * 注意它继承 RuntimeException：Seata 的 @GlobalTransactional 默认只对
 * RuntimeException 回滚，继承 Error/Exception 之外的普通异常需要 rollbackFor 显式声明。
 */
public class BusinessException extends RuntimeException {

    /** 建议直接给 HTTP 状态码：400 参数问题 / 409 业务冲突 */
    private final int code;

    public BusinessException(int code, String message) {
        super(message);
        this.code = code;
    }

    public BusinessException(String message) {
        this(409, message);
    }

    public int getCode() {
        return code;
    }
}
