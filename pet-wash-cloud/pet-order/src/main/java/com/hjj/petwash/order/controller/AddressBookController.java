package com.hjj.petwash.order.controller;

import com.hjj.petwash.order.entity.AddressBook;
import com.hjj.petwash.order.exception.BusinessException;
import com.hjj.petwash.order.service.AddressBookService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 收货地址接口。
 *
 * 路径前缀用 /order/address 而不是 /address：
 * 网关是 /api/order/** + StripPrefix=1，落到本服务必须是 /order/xxx，
 * 否则网关转发过来匹配不上。
 *
 * 身份一律取 X-User-Id（网关验完 JWT 写入），不接受前端传 userId ——
 * 传了也不能用别人的地址。
 */
@Slf4j
@RestController
@RequestMapping("/order/address")
public class AddressBookController {

    @Resource
    private AddressBookService addressBookService;

    /** GET /order/address/list —— 我的地址列表（默认在前） */
    @GetMapping("/list")
    public Map<String, Object> list(@RequestHeader(value = "X-User-Id", required = false) Long loginUserId) {
        Long userId = currentUser(loginUserId);
        List<AddressBook> rows = addressBookService.list(userId);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", rows.size());
        result.put("records", rows);
        return result;
    }

    /** GET /order/address/default —— 默认地址（下单页预选，可能为 null） */
    @GetMapping("/default")
    public AddressBook getDefault(@RequestHeader(value = "X-User-Id", required = false) Long loginUserId) {
        return addressBookService.getDefault(currentUser(loginUserId));
    }

    /**
     * POST /order/address —— 新增
     *
     * 第一条地址自动设为默认（service 层处理）。
     */
    @PostMapping
    public AddressBook create(@RequestHeader(value = "X-User-Id", required = false) Long loginUserId,
                              @RequestBody AddressBook form) {
        return addressBookService.save(currentUser(loginUserId), form, null);
    }

    /**
     * PUT /order/address/{id} —— 修改
     *
     * 注意：这里传 isDefault=0 不会取消默认。
     * 默认地址只能通过「把别的地址设为默认」来转移，保证永远有一个默认地址，
     * 否则下单页会没有预选项。这是有意的，不是漏了。
     */
    @PutMapping("/{id}")
    public AddressBook update(@RequestHeader(value = "X-User-Id", required = false) Long loginUserId,
                              @PathVariable("id") Long id,
                              @RequestBody AddressBook form) {
        return addressBookService.save(currentUser(loginUserId), form, id);
    }

    /** PUT /order/address/{id}/default —— 设为默认 */
    @PutMapping("/{id}/default")
    public Map<String, Object> setDefault(@RequestHeader(value = "X-User-Id", required = false) Long loginUserId,
                                          @PathVariable("id") Long id) {
        addressBookService.setDefault(currentUser(loginUserId), id);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("id", id);
        return result;
    }

    /** DELETE /order/address/{id} —— 删除（删的是默认地址会自动提升最近一条） */
    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@RequestHeader(value = "X-User-Id", required = false) Long loginUserId,
                                      @PathVariable("id") Long id) {
        addressBookService.delete(currentUser(loginUserId), id);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        return result;
    }

    private Long currentUser(Long loginUserId) {
        if (loginUserId == null || loginUserId <= 0) {
            throw new BusinessException(401, "登录状态已失效，请重新登录");
        }
        return loginUserId;
    }
}
