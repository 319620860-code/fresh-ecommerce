package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.entity.Order;
import com.fresh.mapper.OrderMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 商家订单 CSV 导出：分页拼接、行数完整、空数据、字段口径、截断标注与商家隔离。
 * 纯 Mockito 单测：只 mock OrderMapper，导出路径不查明细。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MerchantOrderExportTest {

    @Mock
    private OrderMapper orderMapper;

    @InjectMocks
    private OrderServiceImpl orderService;

    @BeforeAll
    static void initLambdaCache() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Order.class);
    }

    @Test
    @DisplayName("501 条订单跨两页完整导出，条数与内容无缺失")
    void exportsAll501RowsAcrossTwoPages() {
        List<Order> all = ordersDescending(501);
        mockPages(all);

        String csv = export(7L, null, 100_000L);

        String[] lines = lines(csv);
        assertEquals(502, lines.length, "1 行表头 + 501 行数据，条数必须等于实际记录数");
        assertEquals("\"订单号\"", cell(lines[0], 0).replace("\ufeff", ""), "首行必须是表头");
        assertEquals("\"O501\"", cell(lines[1], 0), "表头后第一行按 created_at/id 倒序应为最新订单");
        assertEquals("\"O1\"", cell(lines[501], 0));
        Set<String> orderNos = new LinkedHashSet<>();
        for (int i = 1; i < lines.length; i++) {
            orderNos.add(cell(lines[i], 0));
        }
        assertEquals(501, orderNos.size(), "翻页拼接不得重复");
    }

    @Test
    @DisplayName("分页拼接不重不漏，且排序键稳定为 created_at desc, id desc")
    void paginationIsStableWithoutDuplicatesOrGaps() {
        List<Order> all = ordersDescending(1001);
        mockPages(all);

        String csv = export(7L, null, 100_000L);

        String[] lines = lines(csv);
        assertEquals(1002, lines.length, "1 行表头 + 1001 行数据");
        for (int i = 1; i < lines.length; i++) {
            assertEquals("\"O" + (1001 - (i - 1)) + "\"", cell(lines[i], 0), "第 " + i + " 行数据顺序错误");
        }

        ArgumentCaptor<LambdaQueryWrapper<Order>> captor = wrapperCaptor();
        verify(orderMapper, atLeastOnce()).selectPage(any(), captor.capture());
        String sql = captor.getAllValues().get(0).getSqlSegment().toUpperCase();
        assertTrue(sql.contains("ORDER BY"), "导出必须显式排序，否则翻页可能重复/遗漏：" + sql);
        assertTrue(sql.contains("CREATED_AT"), "排序主键应为 created_at：" + sql);
        assertTrue(sql.contains("ID"), "排序需 id 兜底，保证同一时间创建时次序稳定：" + sql);
        assertTrue(sql.contains("MERCHANT_ID"), "导出必须按商家隔离：" + sql);
        assertTrue(captor.getAllValues().get(0).getParamNameValuePairs().containsValue(7L),
                "查询参数应绑定当前商家");
    }

    @Test
    @DisplayName("空数据只输出表头")
    void emptyDataWritesHeaderOnly() {
        mockPages(List.of());

        String csv = export(7L, null, 100_000L);

        String[] lines = lines(csv);
        assertEquals(1, lines.length, "无数据时文件内容行数应为 0，只有表头");
        String header = stripBom(csv).trim();
        assertEquals("\"订单号\",\"状态\",\"类型\",\"实付金额\",\"收货人\",\"电话\",\"下单时间\"", header);
    }

    @Test
    @DisplayName("字段、列序与既有导出保持一致")
    void csvFieldsAndOrderMatchExistingExport() {
        Order order = new Order();
        order.setId(1L);
        order.setOrderNo("O100");
        order.setStatus("PAID");
        order.setOrderType("SECKILL");
        order.setPayAmount(new BigDecimal("12.50"));
        order.setReceiverName("张三");
        order.setReceiverPhone("13800138000");
        order.setCreatedAt(LocalDateTime.of(2026, 11, 5, 10, 30));
        order.setMerchantId(7L);
        mockPages(List.of(order));

        String csv = export(7L, null, 100_000L);

        String header = lines(csv)[0].trim();
        assertEquals("\"订单号\",\"状态\",\"类型\",\"实付金额\",\"收货人\",\"电话\",\"下单时间\"", header);
        // 商家导出默认脱敏（与 Mock 同口径）：姓名留姓氏、手机留前三后四
        assertEquals("\"O100\",\"已支付\",\"秒杀\",\"12.50\",\"张*\",\"138****8000\",\"2026-11-05 10:30\"",
                lines(csv)[1]);
    }

    @Test
    @DisplayName("超过上限时停止写出并在文件末尾显式标注截断")
    void truncatesAtCapWithExplicitNote() {
        List<Order> all = ordersDescending(5);
        mockPages(all);

        String csv = export(7L, null, 3L);

        String[] lines = lines(csv);
        assertEquals(5, lines.length, "1 行表头 + 3 行数据 + 1 行截断说明");
        assertEquals("\"O5\"", cell(lines[1], 0));
        assertTrue(lines[4].contains("已按上限截断"), "截断必须显式标注，不允许静默：" + lines[4]);
    }

    @Test
    @DisplayName("恰好等于上限且数据已结束时不应误报截断")
    void exactCapWithoutMoreDataHasNoTruncationNote() {
        List<Order> all = ordersDescending(3);
        mockPages(all);

        String csv = export(7L, null, 3L);

        String[] lines = lines(csv);
        assertEquals(4, lines.length, "1 行表头 + 3 行数据，无截断说明");
        assertFalse(csv.contains("已按上限截断"));
    }

    // ---------- helpers ----------

    private String export(Long merchantId, String status, long maxRows) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        long written = orderService.exportMerchantOrdersCsv(merchantId, status, maxRows, out);
        String csv = out.toString(StandardCharsets.UTF_8);
        assertEquals(lines(csv).length - 1 - (csv.contains("已按上限截断") ? 1 : 0), written,
                "返回值应为实际写出的数据行数");
        return csv;
    }

    private void mockPages(List<Order> all) {
        when(orderMapper.selectPage(any(), any())).thenAnswer(invocation -> {
            Page<Order> request = invocation.getArgument(0);
            long size = request.getSize();
            long from = (request.getCurrent() - 1) * size;
            List<Order> slice = List.of();
            if (from < all.size()) {
                slice = all.subList((int) from, (int) Math.min(all.size(), from + size));
            }
            Page<Order> response = new Page<>(request.getCurrent(), size, false);
            response.setRecords(slice);
            return response;
        });
    }

    /** 模拟数据库按 created_at desc, id desc 返回的稳定顺序：id 越大越新 */
    private List<Order> ordersDescending(int count) {
        List<Order> list = new ArrayList<>();
        LocalDateTime base = LocalDateTime.of(2026, 1, 1, 0, 0);
        for (int i = count; i >= 1; i--) {
            Order order = new Order();
            order.setId((long) i);
            order.setOrderNo("O" + i);
            order.setStatus("PAID");
            order.setOrderType("NORMAL");
            order.setPayAmount(new BigDecimal("10.00"));
            order.setReceiverName("收货人" + i);
            order.setReceiverPhone("13800138000");
            order.setCreatedAt(base.plusMinutes(i));
            order.setMerchantId(7L);
            list.add(order);
        }
        return list;
    }

    /** CSV 全文按行切分（含表头，末尾换行不产生空行） */
    private String[] lines(String csv) {
        return stripBom(csv).split("\r\n");
    }

    private String stripBom(String csv) {
        return csv.startsWith("\ufeff") ? csv.substring(1) : csv;
    }

    private String cell(String line, int index) {
        // 仅用于测试固定结构的取值：按 ," 边界切分
        String[] parts = line.split(",", -1);
        return parts[index];
    }

    @SuppressWarnings("unchecked")
    private ArgumentCaptor<LambdaQueryWrapper<Order>> wrapperCaptor() {
        return (ArgumentCaptor<LambdaQueryWrapper<Order>>) (ArgumentCaptor<?>) ArgumentCaptor.forClass(Wrapper.class);
    }
}
