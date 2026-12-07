package com.hjj.petwash.user.service;

import com.hjj.petwash.user.dto.UserDTO;
import com.hjj.petwash.user.dto.UserForm;
import com.hjj.petwash.user.entity.User;
import com.hjj.petwash.user.exception.BusinessException;
import com.hjj.petwash.user.mapper.UserMapper;
import com.hjj.petwash.user.utils.PasswordUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.annotation.Resource;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 用户服务：查库、登录鉴权、增删改查。
 *
 * 改动脉络：
 *   getById / login 从 mock 改成真查库 + BCrypt 密码校验
 *   本次     补全 CRUD（分页列表 / 新增 / 修改 / 删除）
 */
@Slf4j
@Service
public class UserService {

    /** 用户名：3~20 位，字母数字下划线（不含中划线和中文，避免和 token/URL 冲突） */
    private static final Pattern USERNAME_PATTERN = Pattern.compile("^[A-Za-z0-9_]{3,20}$");

    /** 手机号：11 位、1 开头 */
    private static final Pattern PHONE_PATTERN = Pattern.compile("^1\\d{10}$");

    private static final int PASSWORD_MIN = 6;
    private static final int PASSWORD_MAX = 32;
    private static final int NAME_MAX = 50;
    private static final int PAGE_SIZE_MAX = 100;

    @Resource
    private UserMapper userMapper;

    // ------------------------------------------------------------------
    // 查询
    // ------------------------------------------------------------------

    /**
     * 按 id 查询用户，返回 DTO（不暴露 password）。
     * 查不到返回 null，由 Controller 决定返回 404 还是空。
     */
    public UserDTO getById(Long id) {
        User user = userMapper.selectById(id);
        if (user == null) {
            return null;
        }
        return toDTO(user);
    }

    /**
     * 分页列表 + 关键字检索。
     *
     * 分页参数做兜底：page < 1 归 1，size 超出 [1,100] 归 10。
     * 为什么不在 SQL 层用 LIMIT 100 硬挡：offset 已经按 size 算好了，
     * 在这里归一会比在 SQL 里再算一次更清楚。
     */
    public Map<String, Object> page(String keyword, Integer page, Integer size) {
        int p = (page == null || page < 1) ? 1 : page;
        int s = (size == null || size < 1 || size > PAGE_SIZE_MAX) ? 10 : size;
        String kw = StringUtils.hasText(keyword) ? keyword.trim() : null;

        long total = userMapper.countByKeyword(kw);
        List<User> rows = userMapper.selectList(kw, (p - 1) * s, s);

        List<UserDTO> records = new ArrayList<>(rows.size());
        for (User user : rows) {
            records.add(toDTO(user));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total);
        result.put("page", p);
        result.put("size", s);
        result.put("records", records);
        return result;
    }

    // ------------------------------------------------------------------
    // 写操作
    // ------------------------------------------------------------------

    /**
     * 新增用户。
     *
     * 密码在这里就加密成 BCrypt，绝不把明文落到数据库。
     * 用户名重复返回 409 而不是 500 —— 数据库唯一索引也会挡，
     * 但那是最后一道防线，提前查一次能给出可读的提示。
     */
    public UserDTO create(UserForm form) {
        validate(form, true);

        String username = form.getUsername().trim();
        if (userMapper.selectByUsername(username) != null) {
            throw new BusinessException(409, "用户名已存在：" + username);
        }

        User user = new User();
        user.setUsername(username);
        user.setPassword(PasswordUtils.encode(form.getPassword()));
        user.setName(form.getName().trim());
        user.setPhone(trimToNull(form.getPhone()));
        user.setSex(trimToNull(form.getSex()));
        user.setIdNumber(trimToNull(form.getIdNumber()));
        user.setAvatar(trimToNull(form.getAvatar()));

        userMapper.insert(user);
        log.info("新增用户 id={} username={}", user.getId(), username);

        return toDTO(userMapper.selectById(user.getId()));
    }

    /**
     * 修改用户。
     *
     * 两处刻意限制：
     *   1. username 不允许改 —— 它是登录凭证，改了等于换账号，应该走单独的改名流程。
     *   2. 允许改密码，但同样要 BCrypt 加密；不传 password 就保持原密码。
     */
    public UserDTO update(Long id, UserForm form) {
        User existing = userMapper.selectById(id);
        if (existing == null) {
            throw new BusinessException(404, "用户不存在 id=" + id);
        }
        validate(form, false);

        User patch = new User();
        patch.setId(id);
        patch.setName(trimToNull(form.getName()));
        patch.setPhone(trimToNull(form.getPhone()));
        patch.setSex(trimToNull(form.getSex()));
        patch.setIdNumber(trimToNull(form.getIdNumber()));
        patch.setAvatar(trimToNull(form.getAvatar()));
        if (StringUtils.hasText(form.getPassword())) {
            patch.setPassword(PasswordUtils.encode(form.getPassword()));
        }

        boolean nothingToUpdate = patch.getName() == null && patch.getPhone() == null
                && patch.getSex() == null && patch.getIdNumber() == null
                && patch.getAvatar() == null && patch.getPassword() == null;
        if (nothingToUpdate) {
            throw new BusinessException(400, "没有需要修改的字段");
        }

        userMapper.update(patch);
        log.info("修改用户 id={}", id);

        return toDTO(userMapper.selectById(id));
    }

    /**
     * 删除用户。
     *
     * 物理删除。真实业务应该改软删除（加 deleted 字段），
     * 否则用户的历史订单会变成孤儿数据 —— orders.user_id 指向一个不存在的用户。
     * 这里的表还没有 deleted 列，先按物理删除实现，属于已知限制。
     */
    public void delete(Long id) {
        User existing = userMapper.selectById(id);
        if (existing == null) {
            throw new BusinessException(404, "用户不存在 id=" + id);
        }
        userMapper.deleteById(id);
        log.info("删除用户 id={} username={}", id, existing.getUsername());
    }

    // ------------------------------------------------------------------
    // 登录
    // ------------------------------------------------------------------

    /**
     * 登录：校验用户名密码。
     *
     * @param username    用户名
     * @param rawPassword 明文密码
     * @return 校验通过返回用户实体（供签 token），失败返回 null
     */
    public User login(String username, String rawPassword) {
        if (username == null || rawPassword == null) {
            return null;
        }
        User user = userMapper.selectByUsername(username);
        if (user == null) {
            // 用户名不存在 —— 不区分「用户不存在」和「密码错误」，
            // 避免给攻击者枚举用户名的机会。
            log.warn("登录失败：用户名 {} 不存在", username);
            return null;
        }

        if (!PasswordUtils.matches(rawPassword, user.getPassword())) {
            log.warn("登录失败：用户 {} 密码错误", username);
            return null;
        }

        // 平滑迁移：老 MD5 密码登录成功后，升级成 BCrypt。
        if (!PasswordUtils.isBcrypt(user.getPassword())) {
            try {
                String upgraded = PasswordUtils.encode(rawPassword);
                userMapper.updatePassword(user.getId(), upgraded);
                log.info("用户 {} 的 MD5 密码已升级为 BCrypt", username);
            } catch (Exception e) {
                // 升级失败不影响本次登录，下次登录会再试。
                log.error("用户 {} 密码升级失败，不影响登录：{}", username, e.getMessage());
            }
        }

        return user;
    }

    // ------------------------------------------------------------------
    // 内部工具
    // ------------------------------------------------------------------

    /**
     * @param creating true 表示新增（用户名、密码必填）；false 表示修改（都可空）
     */
    private void validate(UserForm form, boolean creating) {
        if (form == null) {
            throw new BusinessException(400, "请求体不能为空");
        }

        if (creating) {
            if (!StringUtils.hasText(form.getUsername())) {
                throw new BusinessException(400, "用户名不能为空");
            }
            if (!USERNAME_PATTERN.matcher(form.getUsername().trim()).matches()) {
                throw new BusinessException(400, "用户名需为 3~20 位字母、数字或下划线");
            }
            if (!StringUtils.hasText(form.getPassword())) {
                throw new BusinessException(400, "密码不能为空");
            }
        }

        if (StringUtils.hasText(form.getPassword())) {
            int len = form.getPassword().length();
            if (len < PASSWORD_MIN || len > PASSWORD_MAX) {
                throw new BusinessException(400,
                        "密码长度需在 " + PASSWORD_MIN + "~" + PASSWORD_MAX + " 位之间");
            }
        }

        if (creating && !StringUtils.hasText(form.getName())) {
            throw new BusinessException(400, "姓名不能为空");
        }
        if (StringUtils.hasText(form.getName()) && form.getName().trim().length() > NAME_MAX) {
            throw new BusinessException(400, "姓名不能超过 " + NAME_MAX + " 个字符");
        }

        if (StringUtils.hasText(form.getPhone())
                && !PHONE_PATTERN.matcher(form.getPhone().trim()).matches()) {
            throw new BusinessException(400, "手机号格式不正确（需 11 位、1 开头）");
        }

        if (StringUtils.hasText(form.getSex())) {
            String sex = form.getSex().trim();
            if (!"0".equals(sex) && !"1".equals(sex)) {
                throw new BusinessException(400, "性别只能是 0（女）或 1（男）");
            }
        }
    }

    private String trimToNull(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        return value.trim();
    }

    private UserDTO toDTO(User user) {
        UserDTO dto = new UserDTO();
        dto.setId(user.getId());
        dto.setUsername(user.getUsername());
        dto.setName(user.getName());
        dto.setPhone(user.getPhone());
        dto.setAvatar(user.getAvatar());
        dto.setSex(user.getSex());
        dto.setCreateTime(user.getCreateTime());
        return dto;
    }
}
