package com.fresh.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.entity.BlindBox;
import com.fresh.entity.BlindBoxItem;
import com.fresh.entity.GreenLedger;
import com.fresh.entity.Order;
import com.fresh.entity.PointsLedger;
import com.fresh.entity.PresaleOrder;
import com.fresh.entity.Product;
import com.fresh.entity.SeckillOrder;
import com.fresh.entity.StockLog;
import com.fresh.entity.User;
import com.fresh.mapper.BlindBoxItemMapper;
import com.fresh.mapper.BlindBoxMapper;
import com.fresh.mapper.GreenLedgerMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.PointsLedgerMapper;
import com.fresh.mapper.PresaleActivityMapper;
import com.fresh.mapper.PresaleOrderMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.SeckillActivityMapper;
import com.fresh.mapper.SeckillOrderMapper;
import com.fresh.mapper.StockLogMapper;
import com.fresh.mapper.UserMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DuplicateKeyException;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 中危④⑤：盲盒库存回补与绿积分回收的重复执行幂等。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ParticipationCleanerIdempotencyTest {

    @Mock private SeckillOrderMapper seckillOrderMapper;
    @Mock private PresaleOrderMapper presaleOrderMapper;
    @Mock private SeckillActivityMapper seckillActivityMapper;
    @Mock private PresaleActivityMapper presaleActivityMapper;
    @Mock private OrderMapper orderMapper;
    @Mock private BlindBoxMapper blindBoxMapper;
    @Mock private BlindBoxItemMapper blindBoxItemMapper;
    @Mock private GreenLedgerMapper greenLedgerMapper;
    @Mock private UserMapper userMapper;
    @Mock private PointsLedgerMapper pointsLedgerMapper;
    @Mock private StockLogMapper stockLogMapper;
    @Mock private ProductMapper productMapper;

    @InjectMocks
    private ParticipationCleaner cleaner;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Order.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), SeckillOrder.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), PresaleOrder.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), GreenLedger.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), StockLog.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), BlindBox.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), BlindBoxItem.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), User.class);

        when(seckillOrderMapper.selectOne(any())).thenReturn(null);
        when(presaleOrderMapper.selectOne(any())).thenReturn(null);
    }

    private Order blindBoxOrder() {
        Order o = new Order();
        o.setId(1L);
        o.setOrderNo("O20261105001");
        o.setRemark("用户备注 [BLIND_BOX:5]");
        return o;
    }

    private GreenLedger green() {
        GreenLedger g = new GreenLedger();
        g.setId(1L);
        g.setUserId(7L);
        g.setOrderNo("O20261105001");
        g.setPoints(20);
        return g;
    }

    private User user() {
        User u = new User();
        u.setId(7L);
        u.setPoints(100L);
        return u;
    }

    private BlindBox box() {
        BlindBox b = new BlindBox();
        b.setId(5L);
        b.setMerchantId(3L);
        b.setStock(2);
        return b;
    }

    private BlindBoxItem item() {
        BlindBoxItem i = new BlindBoxItem();
        i.setId(1L);
        i.setBoxId(5L);
        i.setProductId(10L);
        return i;
    }

    private Product product() {
        Product p = new Product();
        p.setId(10L);
        p.setStock(8);
        return p;
    }

    @Test
    @DisplayName("重复释放：盲盒库存只 +1，绿积分只扣一次")
    void repeatedReleaseIsIdempotent() {
        when(orderMapper.selectById(1L)).thenReturn(blindBoxOrder());
        when(greenLedgerMapper.selectOne(any())).thenReturn(green());
        when(userMapper.selectById(7L)).thenReturn(user());
        when(blindBoxMapper.selectById(5L)).thenReturn(box());
        when(blindBoxMapper.update(any(), any())).thenReturn(1);
        when(blindBoxItemMapper.selectOne(any())).thenReturn(item());
        when(productMapper.selectById(10L)).thenReturn(product());

        // 第一次：无标记、积分流水可插入；第二次：标记已存在、积分流水主键冲突
        when(stockLogMapper.selectCount(any())).thenReturn(0L, 1L);
        when(pointsLedgerMapper.insert(any(PointsLedger.class))).thenReturn(1)
                .thenThrow(new DuplicateKeyException("uk_points_ledger_biz_no"));

        cleaner.releaseByOrderId(1L);
        cleaner.releaseByOrderId(1L);

        verify(blindBoxMapper, times(1)).update(any(), any());
        verify(stockLogMapper, times(1)).insert(any(StockLog.class));
        verify(pointsLedgerMapper, times(2)).insert(any(PointsLedger.class));
        verify(userMapper, times(1)).update(any(), any());
        verify(greenLedgerMapper, never()).selectCount(any());
    }

    @Test
    @DisplayName("库存流水标记已存在时不再回补盲盒库存")
    void markerPreventsSecondRestore() {
        when(orderMapper.selectById(1L)).thenReturn(blindBoxOrder());
        when(stockLogMapper.selectCount(any())).thenReturn(1L);
        when(greenLedgerMapper.selectOne(any())).thenReturn(null);

        cleaner.releaseByOrderId(1L);

        verify(blindBoxMapper, never()).update(any(), any());
        verify(stockLogMapper, never()).insert(any(StockLog.class));
    }
}
