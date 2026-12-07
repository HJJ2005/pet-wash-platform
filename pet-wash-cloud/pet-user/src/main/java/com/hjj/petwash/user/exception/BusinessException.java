package com.hjj.petwash.user.exception;

/**
 * 业务校验失败异常（可预期失败，不是程序 bug）。
 *
 * 与 order 模块的 BusinessException 同构，各服务各留一份（当前没有 pet-common 公共模块）。
 * 按 code 决定 HTTP 状态码：400 参数问题 / 401 未认证 / 409 业务冲突。
 */
public class BusinessException extends RuntimeException {

    /** HTTP 状态码 */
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
