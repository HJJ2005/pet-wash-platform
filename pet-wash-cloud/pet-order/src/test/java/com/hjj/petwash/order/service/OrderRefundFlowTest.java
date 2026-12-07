package com.hjj.petwash.order.service;

import com.hjj.petwash.order.client.InventoryClient;
import com.hjj.petwash.order.exception.BusinessException;
import com.hjj.petwash.order.mapper.OrderMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderRefundFlowTest {

    @Mock
    private OrderMapper orderMapper;

    @Mock
    private InventoryClient inventoryClient;

    @InjectMocks
    private OrderService orderService;

    @Test
    void rejectsRefundForPendingConfirmationWithoutRestoringInventory() {
        when(orderMapper.selectById(1L)).thenReturn(order(1L, 7L, 4));

        BusinessException error = assertThrows(
                BusinessException.class, () -> orderService.refund(1L, 7L, "change of plan"));

        assertEquals(409, error.getCode());
        verify(orderMapper, never()).refund(1L, "change of plan");
        verify(orderMapper, never()).selectDetailForRefund(1L);
        verify(inventoryClient, never()).restore(42L, 1);
    }

    @Test
    void rejectsDuplicateRefundWithoutRestoringInventoryAgain() {
        when(orderMapper.selectById(1L)).thenReturn(order(1L, 7L, 7));

        BusinessException error = assertThrows(
                BusinessException.class, () -> orderService.refund(1L, 7L, "duplicate"));

        assertEquals(409, error.getCode());
        verify(orderMapper, never()).refund(1L, "duplicate");
        verify(orderMapper, never()).selectDetailForRefund(1L);
        verify(inventoryClient, never()).restore(42L, 1);
    }

    @Test
    void rejectsRefundForAnotherUsersOrderBeforeAnyMutation() {
        when(orderMapper.selectById(1L)).thenReturn(order(1L, 99L, 2));

        BusinessException error = assertThrows(
                BusinessException.class, () -> orderService.refund(1L, 7L, "not my order"));

        assertEquals(403, error.getCode());
        verify(orderMapper, never()).refund(1L, "not my order");
        verify(orderMapper, never()).selectDetailForRefund(1L);
        verify(inventoryClient, never()).restore(42L, 1);
    }

    @Test
    void rejectsRefundWhenStatusChangesBeforeConditionalUpdate() {
        when(orderMapper.selectById(1L)).thenReturn(order(1L, 7L, 2));
        when(orderMapper.refund(1L, "customer request")).thenReturn(0);

        BusinessException error = assertThrows(
                BusinessException.class, () -> orderService.refund(1L, 7L, "customer request"));

        assertEquals(409, error.getCode());
        verify(orderMapper, never()).selectDetailForRefund(1L);
        verify(inventoryClient, never()).restore(42L, 1);
    }

    @Test
    void rejectsPaidOrderCancellationWithoutRestoringInventory() {
        when(orderMapper.selectById(1L)).thenReturn(order(1L, 7L, 2));

        BusinessException error = assertThrows(
                BusinessException.class, () -> orderService.cancelByUser(1L, 7L, "cancel"));

        assertEquals(409, error.getCode());
        verify(orderMapper, never()).advanceStatus(1L, 1, 6, "cancel");
        verify(orderMapper, never()).selectDetailForRefund(1L);
        verify(inventoryClient, never()).restore(42L, 1);
    }

    @Test
    void refundsEligibleOrderAndRestoresItsInventoryOnce() {
        Map<String, Object> original = order(1L, 7L, 2);
        Map<String, Object> refunded = order(1L, 7L, 7);
        when(orderMapper.selectById(1L)).thenReturn(original, refunded);
        when(orderMapper.refund(1L, "customer request")).thenReturn(1);
        when(orderMapper.selectDetailForRefund(1L)).thenReturn(Collections.singletonList(detail(42L, 1)));
        when(inventoryClient.restore(42L, 1)).thenReturn(Collections.singletonMap("success", true));

        Map<String, Object> result = orderService.refund(1L, 7L, " customer request ");

        assertEquals(7, result.get("status"));
        verify(orderMapper).refund(1L, "customer request");
        verify(inventoryClient).restore(42L, 1);
    }

    private Map<String, Object> order(Long id, Long userId, int status) {
        Map<String, Object> row = new HashMap<>();
        row.put("id", id);
        row.put("number", "PW-" + id);
        row.put("userId", userId);
        row.put("status", status);
        return row;
    }

    private Map<String, Object> detail(Long dishId, int count) {
        Map<String, Object> row = new HashMap<>();
        row.put("dishId", dishId);
        row.put("number", count);
        return row;
    }
}
