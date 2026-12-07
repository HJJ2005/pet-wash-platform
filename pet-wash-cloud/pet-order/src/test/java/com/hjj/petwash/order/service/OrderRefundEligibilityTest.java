package com.hjj.petwash.order.service;

import com.hjj.petwash.order.exception.BusinessException;
import com.hjj.petwash.order.mapper.OrderMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderRefundEligibilityTest {

    @Mock
    private OrderMapper orderMapper;

    @InjectMocks
    private OrderService orderService;

    @Test
    void onlyPaidAndInServiceOrdersAreEligible() {
        when(orderMapper.selectById(1L)).thenReturn(order(1L, 10L, 2));
        when(orderMapper.selectById(2L)).thenReturn(order(2L, 10L, 3));
        when(orderMapper.selectById(3L)).thenReturn(order(3L, 10L, 4));

        assertTrue((Boolean) orderService.refundEligibility(1L, 10L).get("eligible"));
        assertTrue((Boolean) orderService.refundEligibility(2L, 10L).get("eligible"));

        Map<String, Object> pendingConfirmation = orderService.refundEligibility(3L, 10L);
        assertFalse((Boolean) pendingConfirmation.get("eligible"));
        assertEquals("待确认", pendingConfirmation.get("statusText"));
        assertEquals("当前状态不支持在此流程退款，可联系门店处理。", pendingConfirmation.get("message"));
        verify(orderMapper).selectById(1L);
        verify(orderMapper).selectById(2L);
        verify(orderMapper).selectById(3L);
    }

    @Test
    void rejectsRefundEligibilityLookupForAnotherUsersOrder() {
        when(orderMapper.selectById(7L)).thenReturn(order(7L, 99L, 4));

        assertThrows(BusinessException.class, () -> orderService.refundEligibility(7L, 10L));
        verify(orderMapper).selectById(7L);
    }

    private Map<String, Object> order(Long id, Long userId, int status) {
        Map<String, Object> row = new HashMap<>();
        row.put("id", id);
        row.put("number", "PW-" + id);
        row.put("userId", userId);
        row.put("status", status);
        return row;
    }
}
