package com.hjj.petwash.inventory.handler;

import io.seata.rm.datasource.exec.LockConflictException;
import io.seata.rm.datasource.exec.LockWaitTimeoutException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 库存服务的异常处理 —— 专治 Seata 全局锁冲突。
 *
 * ## 为什么需要这一层
 * AT 模式写数据前要向 TC 申请**全局锁**，防止两个全局事务改同一行（脏写）。
 * 压测时 30 个并发全局事务同时改 stock:1，只有 1 个能拿到锁，
 * 其余按 client.rm.lock.retryInterval × retryTimes（默认 10ms × 30）排队重试，
 * 超时后抛：
 *   LockConflictException: get global lock fail, lockKeys:stock:1
 *   LockWaitTimeoutException: Global lock wait timeout
 *
 * 这两个异常是在 **事务提交阶段**（ConnectionProxy.commit）抛的，
 * 会冒泡出 Service、冒泡到 DispatcherServlet，所以能在这里接到。
 *
 * ## 为什么返回 200 + success=false，而不是 503
 * order 侧的 Feign 把非 2xx 一律当 FeignException，反而拿不到 body 里的信息，
 * 最终会被包成 500「服务内部错误」——语义全错，还丢失了真实原因。
 * 所以这里统一用 200 + success=false + code=503 表达「暂时不可用」，
 * 由 order 侧读取 code 后再翻译成对用户的提示。
 */
@Slf4j
@RestControllerAdvice
public class InventoryExceptionHandler {

    @ExceptionHandler({LockConflictException.class, LockWaitTimeoutException.class, QueryTimeoutException.class})
    public Map<String, Object> handleGlobalLockConflict(Exception e) {
        log.warn("全局锁获取失败（热点行并发过高）: {}", e.getMessage());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", false);
        result.put("code", 503);
        result.put("message", "该商品下单过于集中，请稍后重试");
        return result;
    }
}
