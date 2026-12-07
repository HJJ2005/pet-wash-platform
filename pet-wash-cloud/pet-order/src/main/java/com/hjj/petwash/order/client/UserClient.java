package com.hjj.petwash.order.client;

import com.hjj.petwash.order.client.fallback.UserClientFallbackFactory;
import com.hjj.petwash.order.dto.UserDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/**
 * 用户服务 Feign 客户端 —— 产出的第一个 Feign 接口。
 *
 * 关键点：
 * 1. @FeignClient(name = "pet-user") 只写【服务名】，不写 IP 和端口。
 *    真实地址由 LoadBalancer 在运行时向 Nacos 查询后得到。
 * 2. @PathVariable 必须显式写出参数名 "id"，否则启动/调用时会因为拿不到
 *    参数名而报错（编译默认不保留方法参数名）。
 */
@FeignClient(name = "pet-user", fallbackFactory = UserClientFallbackFactory.class)
public interface UserClient {

    /**
     * 按 id 查询用户。
     *
     * @param id 用户 id
     * @return 用户信息；注意 order 侧 UserDTO 的字段需与 pet-user 侧一致
     */
    @GetMapping("/user/{id}")
    UserDTO getById(@PathVariable("id") Long id);
}
