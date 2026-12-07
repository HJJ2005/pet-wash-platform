package com.hjj.petwash.catalog.exception;

/**
 * 业务校验失败异常（可预期失败，不是程序 bug）。
 *
 * 与 order / user 模块的 BusinessException 同构，各服务各留一份
 *（当前没有 pet-common 公共模块，跨模块共享要靠它）。
 * code 直接给 HTTP 状态码：400 参数错 / 404 不存在 / 409 冲突。
 */
public class BusinessException extends RuntimeException {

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
