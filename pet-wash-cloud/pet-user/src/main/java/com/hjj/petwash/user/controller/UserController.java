package com.hjj.petwash.user.controller;

import com.hjj.petwash.user.dto.UserDTO;
import com.hjj.petwash.user.dto.UserForm;
import com.hjj.petwash.user.entity.User;
import com.hjj.petwash.user.exception.BusinessException;
import com.hjj.petwash.user.service.UserService;
import com.hjj.petwash.user.utils.JwtUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 用户服务对外接口。
 *
 * getById 和 login 从 mock 改为真查库（pet_user.user）。
 * 本次：补全 CRUD —— 列表 / 新增 / 修改 / 删除。
 *
 * 路径顺序提醒：/list 必须写在 /{id} 之前吗？不需要。
 * Spring 的路径匹配里，字面量 "/list" 优先级高于占位符 "/{id}"，
 * 所以 /user/list 不会去尝试把 "list" 解析成 Long。
 */
@Slf4j
@RestController
@RequestMapping("/user")
public class UserController {

    @Resource
    private UserService userService;

    /**
     * 分页列表。
     *
     * GET /user/list?page=1&size=10&keyword=user
     */
    @GetMapping("/list")
    public Map<String, Object> list(@RequestParam(value = "page", defaultValue = "1") Integer page,
                                    @RequestParam(value = "size", defaultValue = "10") Integer size,
                                    @RequestParam(value = "keyword", required = false) String keyword) {
        return userService.page(keyword, page, size);
    }

    /**
     * 按 id 查询用户 —— 被 order 通过 Feign 调用。
     * 查不到返回 null（Feign 侧收到 200 + null body，由 order 判空）。
     */
    @GetMapping("/{id}")
    public UserDTO getById(@PathVariable("id") Long id) {
        // 这行日志用来验证 traceId 是否从 order 透传过来
        log.info("【用户服务】查询用户 id={}", id);
        return userService.getById(id);
    }

    /**
     * 注册（C 端用户自助注册）。
     *
     * 网关白名单放行 /api/user/register，所以这个接口不需要先登录。
     * 注册成功后直接签发 token，前端不用再让用户登录一次。
     *
     * 注意：用户名唯一性、密码强度等校验都在 UserService.create 里，
     * 这里只负责「注册完顺手登录」这件事。
     */
    @PostMapping("/register")
    public Map<String, Object> register(@RequestBody UserForm form) {
        UserDTO created = userService.create(form);

        Map<String, Object> claims = new HashMap<>();
        claims.put("userId", created.getId());
        claims.put("username", created.getUsername());
        claims.put("role", "CUSTOMER");

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("token", JwtUtil.createJWT(jwtSecret, JWT_TTL, claims));
        result.put("userId", created.getId());
        result.put("username", created.getUsername());
        result.put("name", created.getName());
        result.put("role", "CUSTOMER");
        return result;
    }

    /**
     * 新增用户。
     *
     * POST /user
     * {"username":"user_4","password":"123456","name":"宠物主人4","phone":"13800000004"}
     */
    @PostMapping
    public UserDTO create(@RequestBody UserForm form) {
        return userService.create(form);
    }

    /**
     * 修改用户（局部更新，只改传了的字段）。
     *
     * PUT /user/{id}
     * {"name":"新名字","phone":"13900000000"}          // 不改密码
     * {"name":"新名字","password":"654321"}            // 同时改密码
     */
    @PutMapping("/{id}")
    public UserDTO update(@PathVariable("id") Long id, @RequestBody UserForm form) {
        return userService.update(id, form);
    }

    /**
     * 删除用户。
     *
     * DELETE /user/{id}
     */
    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable("id") Long id) {
        userService.delete(id);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("message", "用户已删除 id=" + id);
        return result;
    }

    /**
     * 登录接口：查库校验密码，通过才签发 token。
     *
     * 网关白名单放行 /api/user/login，所以调用本身不需要 token。
     *
     * @param username 用户名
     * @param password 明文密码
     * @return 成功：{token, userId, username, name}；失败：抛 401 由全局异常处理
     */
    @PostMapping("/login")
    public Map<String, Object> login(@RequestParam("username") String username,
                                     @RequestParam("password") String password) {
        User user = userService.login(username, password);
        if (user == null) {
            // 用户名或密码错误，统一返回 401，不区分具体原因
            // （避免给攻击者枚举用户名的机会）
            throw new BusinessException(401, "用户名或密码错误");
        }

        Map<String, Object> claims = new HashMap<>();
        claims.put("userId", user.getId());
        claims.put("username", user.getUsername());
        String role = "ADMIN".equals(user.getRole()) ? "ADMIN" : "CUSTOMER";
        claims.put("role", role);

        String token = JwtUtil.createJWT(jwtSecret, JWT_TTL, claims);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("token", token);
        result.put("userId", user.getId());
        result.put("username", user.getUsername());
        result.put("name", user.getName());
        result.put("role", role);
        return result;
    }

    @Value("${pet.jwt.cloud-secret-key}")
    private String jwtSecret;

    /** token 有效期 2 小时，与单体 pet.jwt.user-ttl 一致 */
    private static final long JWT_TTL = 7200000L;
}
