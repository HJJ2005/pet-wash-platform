package com.hjj.petwash.order.service;

import com.hjj.petwash.order.entity.AddressBook;
import com.hjj.petwash.order.exception.BusinessException;
import com.hjj.petwash.order.mapper.AddressBookMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;
import java.util.List;

/**
 * 收货地址。
 *
 * 三个地方用了「让数据库裁决」而不是「先查再判断」：
 *   ① 设默认：先清后设，放在一个事务里
 *   ② 删默认：删完把最近的一条顶上
 *   ③ 新增首条：自动设为默认
 * 目的都是同一个 —— 用户任何时候都该有一个可用的默认地址，
 * 否则下单页会没有默认选项。
 */
@Slf4j
@Service
public class AddressBookService {

    private static final int MAX_ADDRESS_PER_USER = 20;

    @Resource
    private AddressBookMapper addressBookMapper;

    public List<AddressBook> list(Long userId) {
        return addressBookMapper.selectByUser(userId);
    }

    public AddressBook getDefault(Long userId) {
        return addressBookMapper.selectDefault(userId);
    }

    public AddressBook getOwned(Long id, Long userId) {
        AddressBook ab = addressBookMapper.selectByIdAndUser(id, userId);
        if (ab == null) {
            // 不区分「不存在」和「不是你的」，避免探测别人的地址 id
            throw new BusinessException(404, "地址不存在");
        }
        return ab;
    }

    /**
     * 新增或修改。
     *
     * isDefault 传 1 时才走设默认流程；不传/传 0 就保持原状 ——
     * 修改地址内容不该顺手把默认状态改掉。
     */
    @Transactional(rollbackFor = Exception.class)
    public AddressBook save(Long userId, AddressBook form, Long id) {
        validate(form);

        boolean first = addressBookMapper.countByUser(userId) == 0;
        if (first && id == null) {
            // 第一条地址自动设默认，否则新用户下单时没有可选地址
            form.setIsDefault(1);
        } else if (form.getIsDefault() != null && form.getIsDefault() == 1) {
            // 先清后设：顺序反了会撞 uk_user_default
            addressBookMapper.clearDefaultExcept(userId, id == null ? -1L : id);
        }

        if (id == null) {
            if (addressBookMapper.countByUser(userId) >= MAX_ADDRESS_PER_USER) {
                throw new BusinessException(400, "地址数量已达上限 " + MAX_ADDRESS_PER_USER + " 条");
            }
            form.setUserId(userId);
            if (form.getIsDefault() == null) {
                form.setIsDefault(0);
            }
            addressBookMapper.insert(form);
            log.info("【地址】新增 userId={} id={} default={}", userId, form.getId(), form.getIsDefault());
            return form;
        }

        // 修改：先确认归属，再更新（update 语句里也带 user_id，双重保险）
        getOwned(id, userId);
        form.setId(id);
        form.setUserId(userId);
        addressBookMapper.update(form);

        // update 语句刻意不碰 is_default（默认与否只走一条路径），
        // 所以这里要显式补一次 —— 否则前端在编辑弹窗里勾了"设为默认"会无效。
        if (form.getIsDefault() != null && form.getIsDefault() == 1) {
            addressBookMapper.markDefault(id, userId);
        }
        log.info("【地址】修改 userId={} id={} default={}", userId, id, form.getIsDefault());
        return addressBookMapper.selectByIdAndUser(id, userId);
    }

    /**
     * 设为默认。
     *
     * 先 getOwned 确认归属，再「先清后设」。
     * 两步在同一个事务里 —— 清完没设上，用户就没默认地址了。
     */
    @Transactional(rollbackFor = Exception.class)
    public void setDefault(Long userId, Long id) {
        getOwned(id, userId);
        addressBookMapper.clearDefaultExcept(userId, id);
        addressBookMapper.markDefault(id, userId);
        log.info("【地址】设默认 userId={} id={}", userId, id);
    }

    /**
     * 删除。
     *
     * 删的如果是默认地址，把最近修改的一条顶上 ——
     * 否则用户删掉默认地址后，下单页一片空白。
     */
    @Transactional(rollbackFor = Exception.class)
    public void delete(Long userId, Long id) {
        AddressBook ab = getOwned(id, userId);
        addressBookMapper.delete(id, userId);

        if (ab.getIsDefault() != null && ab.getIsDefault() == 1) {
            addressBookMapper.promoteLatest(userId);
            log.info("【地址】删除默认地址，已提升最近一条 userId={}", userId);
        }
        log.info("【地址】删除 userId={} id={}", userId, id);
    }

    private void validate(AddressBook form) {
        if (form.getConsignee() == null || form.getConsignee().trim().isEmpty()) {
            throw new BusinessException(400, "收货人不能为空");
        }
        if (form.getPhone() == null || !form.getPhone().matches("\\d{11}")) {
            throw new BusinessException(400, "手机号格式不正确");
        }
        if (isEmpty(form.getProvince()) || isEmpty(form.getCity()) || isEmpty(form.getDistrict())) {
            throw new BusinessException(400, "请选择省市区");
        }
        if (isEmpty(form.getDetail())) {
            throw new BusinessException(400, "详细地址不能为空");
        }
    }

    private boolean isEmpty(String s) {
        return s == null || s.trim().isEmpty();
    }
}
