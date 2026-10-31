package com.fresh.config;

import com.fresh.entity.Address;
import com.fresh.entity.BlindBox;
import com.fresh.entity.BlindBoxItem;
import com.fresh.entity.DiscountReminder;
import com.fresh.entity.GreenLedger;
import com.fresh.entity.InviteRecord;
import com.fresh.entity.Order;
import com.fresh.entity.OrderItem;
import com.fresh.entity.Payment;
import com.fresh.entity.PointsLedger;
import com.fresh.entity.Product;
import com.fresh.entity.User;
import com.fresh.mapper.AddressMapper;
import com.fresh.mapper.BlindBoxItemMapper;
import com.fresh.mapper.BlindBoxMapper;
import com.fresh.mapper.DiscountReminderMapper;
import com.fresh.mapper.GreenLedgerMapper;
import com.fresh.mapper.InviteRecordMapper;
import com.fresh.mapper.LogisticsTraceMapper;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.PaymentMapper;
import com.fresh.mapper.PointsLedgerMapper;
import com.fresh.mapper.PresaleActivityMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.UserMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 10-29 之后新上功能（惜食盲盒 / 绿色账本 / 邀请有礼）的演示种子判据。
 * 台账 ㊲ 那一类缺陷的教训：行数够不代表页面成立——这几块必须验证
 * 「盒价低于原价」「账本行有对应的积分流水」「已发奖的关系真有已支付订单」，
 * 以及重复启动零增长（tests/seed_coverage_audit.py 里同判据的 SQL 版本）。
 */
@ExtendWith(MockitoExtension.class)
class DemoNewFeatureSeedTest {

    @Mock private UserMapper userMapper;
    @Mock private OrderMapper orderMapper;
    @Mock private OrderItemMapper orderItemMapper;
    @Mock private ProductMapper productMapper;
    @Mock private AddressMapper addressMapper;
    @Mock private PaymentMapper paymentMapper;
    @Mock private LogisticsTraceMapper logisticsTraceMapper;
    @Mock private PresaleActivityMapper presaleActivityMapper;
    @Mock private DiscountReminderMapper discountReminderMapper;
    @Mock private BlindBoxMapper blindBoxMapper;
    @Mock private BlindBoxItemMapper blindBoxItemMapper;
    @Mock private GreenLedgerMapper greenLedgerMapper;
    @Mock private InviteRecordMapper inviteRecordMapper;
    @Mock private PointsLedgerMapper pointsLedgerMapper;

    @InjectMocks private DemoDataInitializer initializer;

    private static final String GREEN_NO = "FDEMO0008GREEN";

    private Product product(long id, String name, String price, long merchantId) {
        Product p = new Product();
        p.setId(id);
        p.setName(name);
        p.setPrice(new BigDecimal(price));
        p.setStock(80);
        p.setStatus(1);
        p.setMerchantId(merchantId);
        p.setMainImage("/products/" + id + ".jpg");
        return p;
    }

    private Address address() {
        Address a = new Address();
        a.setId(1L);
        a.setUserId(3L);
        a.setReceiver("张三");
        a.setPhone("13800000003");
        a.setProvince("四川省");
        a.setCity("成都市");
        a.setDistrict("锦江区");
        a.setDetail("某街 1 号");
        return a;
    }

    @Test
    @DisplayName("盲盒：同名盒已存在 → 零增长，不再插盒也不再插明细")
    void existingBlindBoxIsNotSeededAgain() {
        when(blindBoxMapper.selectCount(any())).thenReturn(1L);

        ReflectionTestUtils.invokeMethod(initializer, "initBlindBoxes");

        verify(blindBoxMapper, never()).insert(any(BlindBox.class));
        verify(blindBoxItemMapper, never()).insert(any(BlindBoxItem.class));
    }

    @Test
    @DisplayName("盲盒：盒价必须低于内含原价合计，明细按拾取到的商品逐条落")
    void blindBoxPriceStaysBelowOriginalTotal() {
        when(blindBoxMapper.selectCount(any())).thenReturn(0L);
        when(presaleActivityMapper.selectCount(any())).thenReturn(0L);
        when(productMapper.selectOne(any())).thenReturn(
                product(12, "有机菠菜 300g", "9.90", 1L),
                product(7, "散养土鸡蛋 30枚", "35.80", 1L),
                null, null);

        ReflectionTestUtils.invokeMethod(initializer, "initBlindBoxes");

        ArgumentCaptor<BlindBox> captor = ArgumentCaptor.forClass(BlindBox.class);
        verify(blindBoxMapper).insert(captor.capture());
        BlindBox box = captor.getValue();
        assertEquals(0, new BigDecimal("45.70").compareTo(box.getOriginalTotal()));
        assertTrue(box.getPrice().compareTo(box.getOriginalTotal()) < 0, "惜食盒省不出钱就没有意义");
        assertEquals(1, box.getStatus());
        assertEquals(1L, box.getMerchantId());
        verify(blindBoxItemMapper, times(2)).insert(any(BlindBoxItem.class));
    }

    @Test
    @DisplayName("绿色账本：库里没有生效中的临期折扣 → 整块跳过，不造无依据的减碳数字")
    void greenLedgerSkippedWithoutActiveDiscount() {
        User demo = new User();
        demo.setId(3L);
        demo.setUsername("user");
        when(userMapper.selectOne(any())).thenReturn(demo);
        when(discountReminderMapper.selectOne(any())).thenReturn(null);

        ReflectionTestUtils.invokeMethod(initializer, "initGreenLedger");

        verify(greenLedgerMapper, never()).insert(any(GreenLedger.class));
        verify(orderMapper, never()).insert(any(Order.class));
    }

    @Test
    @DisplayName("绿色账本：成交价取折扣价、实付=货款+运费、减碳与绿积分同 GreenService 口径")
    void greenLedgerAnchorsToDiscountedPaidOrder() {
        User demo = new User();
        demo.setId(3L);
        demo.setUsername("user");
        demo.setPoints(100L);
        when(userMapper.selectOne(any())).thenReturn(demo);
        DiscountReminder dr = new DiscountReminder();
        dr.setProductId(4L);
        dr.setDiscountPrice(new BigDecimal("55.93"));
        when(discountReminderMapper.selectOne(any())).thenReturn(dr);
        Product blueberry = product(4, "云南蓝莓 12盒（中大果）", "79.90", 1L);
        blueberry.setSpecWeight(1440);
        when(productMapper.selectById(4L)).thenReturn(blueberry);
        when(greenLedgerMapper.selectCount(any())).thenReturn(0L);
        when(orderMapper.selectOne(any())).thenReturn(null);
        when(addressMapper.selectOne(any())).thenReturn(address());
        when(logisticsTraceMapper.selectCount(any())).thenReturn(0L);
        when(pointsLedgerMapper.selectCount(any())).thenReturn(0L);
        when(userMapper.selectById(3L)).thenReturn(demo);

        ReflectionTestUtils.invokeMethod(initializer, "initGreenLedger");

        ArgumentCaptor<Order> orderCaptor = ArgumentCaptor.forClass(Order.class);
        verify(orderMapper).insert(orderCaptor.capture());
        Order anchor = orderCaptor.getValue();
        assertEquals(GREEN_NO, anchor.getOrderNo());
        assertEquals("PAID", anchor.getStatus());
        assertEquals(0, new BigDecimal("117.86").compareTo(anchor.getPayAmount()));
        assertEquals(0, anchor.getPayAmount()
                .compareTo(anchor.getTotalAmount().add(anchor.getFreightAmount())), "实付必须等于货款+运费");

        ArgumentCaptor<OrderItem> itemCaptor = ArgumentCaptor.forClass(OrderItem.class);
        verify(orderItemMapper).insert(itemCaptor.capture());
        assertEquals(0, new BigDecimal("55.93").compareTo(itemCaptor.getValue().getPrice()));
        assertEquals(2, itemCaptor.getValue().getQuantity());

        verify(paymentMapper).insert(any(Payment.class));
        ArgumentCaptor<GreenLedger> greenCaptor = ArgumentCaptor.forClass(GreenLedger.class);
        verify(greenLedgerMapper).insert(greenCaptor.capture());
        GreenLedger g = greenCaptor.getValue();
        assertEquals(anchor.getId(), g.getOrderId());
        assertEquals(0, new BigDecimal("2.880").compareTo(g.getWeightKg()));
        assertEquals(0, new BigDecimal("7.200").compareTo(g.getCo2Kg()));
        assertEquals(10, g.getPoints());

        // 账本行与积分流水必须同落，否则「惜食减碳 10 分」在积分明细里查无此事
        ArgumentCaptor<PointsLedger> pointsCaptor = ArgumentCaptor.forClass(PointsLedger.class);
        verify(pointsLedgerMapper).insert(pointsCaptor.capture());
        assertEquals("GREEN:" + GREEN_NO, pointsCaptor.getValue().getBizNo());
        assertEquals(10, pointsCaptor.getValue().getPoints());
        verify(userMapper).update(any(), any());
    }

    @Test
    @DisplayName("绿色账本：已有同单号账本行 → 零增长，不重复加积分")
    void existingGreenLedgerIsNotSeededAgain() {
        User demo = new User();
        demo.setId(3L);
        demo.setUsername("user");
        when(userMapper.selectOne(any())).thenReturn(demo);
        DiscountReminder dr = new DiscountReminder();
        dr.setProductId(4L);
        dr.setDiscountPrice(new BigDecimal("55.93"));
        when(discountReminderMapper.selectOne(any())).thenReturn(dr);
        when(productMapper.selectById(4L)).thenReturn(product(4, "云南蓝莓 12盒（中大果）", "79.90", 1L));
        when(greenLedgerMapper.selectCount(any())).thenReturn(1L);

        ReflectionTestUtils.invokeMethod(initializer, "initGreenLedger");

        verify(greenLedgerMapper, never()).insert(any(GreenLedger.class));
        verify(orderMapper, never()).insert(any(Order.class));
        verify(userMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("邀请：被邀请人确有已支付订单才标已发奖，并双向各落 50 分流水")
    void rewardedInviteRequiresPaidOrder() {
        User inviter = new User();
        inviter.setId(3L);
        inviter.setUsername("user");
        inviter.setPoints(100L);
        User friend = new User();
        friend.setId(13L);
        friend.setUsername("user01");
        friend.setRole("USER");
        friend.setPoints(200L);
        when(userMapper.selectOne(any())).thenReturn(inviter);
        when(userMapper.selectList(any())).thenReturn(List.of(friend));
        when(inviteRecordMapper.selectCount(any())).thenReturn(0L);
        when(orderMapper.selectCount(any())).thenReturn(1L);
        when(pointsLedgerMapper.selectCount(any())).thenReturn(0L);
        when(userMapper.selectById(any())).thenReturn(inviter);

        ReflectionTestUtils.invokeMethod(initializer, "initInviteRecords");

        ArgumentCaptor<InviteRecord> captor = ArgumentCaptor.forClass(InviteRecord.class);
        verify(inviteRecordMapper).insert(captor.capture());
        assertEquals(3L, captor.getValue().getInviterId());
        assertEquals(13L, captor.getValue().getInviteeId());
        assertEquals("FD0003", captor.getValue().getCode());
        assertEquals(1, captor.getValue().getRewarded());
        ArgumentCaptor<PointsLedger> pointsCaptor = ArgumentCaptor.forClass(PointsLedger.class);
        verify(pointsLedgerMapper, times(2)).insert(pointsCaptor.capture());
        List<String> bizNos = pointsCaptor.getAllValues().stream().map(PointsLedger::getBizNo).toList();
        assertTrue(bizNos.contains("INVITE:13"));
        assertTrue(bizNos.contains("INVITED:13"));
    }

    @Test
    @DisplayName("邀请：被邀请人还没有已支付订单 → 只建关系，不发奖、不写流水")
    void pendingInviteStaysUnrewarded() {
        User inviter = new User();
        inviter.setId(3L);
        inviter.setUsername("user");
        User friend = new User();
        friend.setId(14L);
        friend.setUsername("user02");
        friend.setRole("USER");
        when(userMapper.selectOne(any())).thenReturn(inviter);
        when(userMapper.selectList(any())).thenReturn(List.of(friend));
        when(inviteRecordMapper.selectCount(any())).thenReturn(0L);
        when(orderMapper.selectCount(any())).thenReturn(0L);

        ReflectionTestUtils.invokeMethod(initializer, "initInviteRecords");

        ArgumentCaptor<InviteRecord> captor = ArgumentCaptor.forClass(InviteRecord.class);
        verify(inviteRecordMapper).insert(captor.capture());
        assertEquals(0, captor.getValue().getRewarded());
        verify(pointsLedgerMapper, never()).insert(any(PointsLedger.class));
    }

    @Test
    @DisplayName("邀请：测试一次性账号（qa_/e2e_/rt 前缀）不进演示账")
    void testFixturesAreNotInvitedIntoDemoData() {
        User inviter = new User();
        inviter.setId(3L);
        inviter.setUsername("user");
        User residue = new User();
        residue.setId(68L);
        residue.setUsername("qa_idor_33714227");
        residue.setRole("USER");
        when(userMapper.selectOne(any())).thenReturn(inviter);
        when(userMapper.selectList(any())).thenReturn(List.of(residue));

        ReflectionTestUtils.invokeMethod(initializer, "initInviteRecords");

        verify(inviteRecordMapper, never()).insert(any(InviteRecord.class));
    }
}
