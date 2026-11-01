package com.fresh.algorithm;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 节气纯函数单测（与演示镜像 {@code web-preview/lib/solar-term.js} 同一张表的判据）。
 *
 * <p>消费者端「节气秒杀专场」页头与商家侧节气推荐都取这一个函数：两侧同一天算出不同节气，
 * 演示站与真后端就会各说各的节令文案。这里把 24 个节气的起始日逐一钉死，
 * 并锁住两条边界——起始日当天即换成该节气，以及 1 月 1—4 日这段「表头之前」的日子
 * 两侧都按小寒计（镜像 {@code currentTerm} 取不到就落 TERMS[0]，本实现同结果）。</p>
 */
class SolarTermTest {

    /** 节气起始日：月、日、应命中的节气名（与镜像 TERMS 逐行对齐） */
    private record Boundary(int month, int day, String name) {
    }

    private static final List<Boundary> STARTS = List.of(
            new Boundary(1, 5, "小寒"), new Boundary(1, 20, "大寒"),
            new Boundary(2, 4, "立春"), new Boundary(2, 19, "雨水"),
            new Boundary(3, 6, "惊蛰"), new Boundary(3, 21, "春分"),
            new Boundary(4, 5, "清明"), new Boundary(4, 20, "谷雨"),
            new Boundary(5, 6, "立夏"), new Boundary(5, 21, "小满"),
            new Boundary(6, 6, "芒种"), new Boundary(6, 21, "夏至"),
            new Boundary(7, 7, "小暑"), new Boundary(7, 23, "大暑"),
            new Boundary(8, 8, "立秋"), new Boundary(8, 23, "处暑"),
            new Boundary(9, 8, "白露"), new Boundary(9, 23, "秋分"),
            new Boundary(10, 8, "寒露"), new Boundary(10, 23, "霜降"),
            new Boundary(11, 7, "立冬"), new Boundary(11, 22, "小雪"),
            new Boundary(12, 7, "大雪"), new Boundary(12, 22, "冬至"));

    @Test
    @DisplayName("24 个节气起始日与镜像同表：起始日当天即换成该节气，前一天仍是上一个")
    void everyTermStartsOnItsOwnDay() {
        assertEquals(24, STARTS.size(), "节气数必须是 24");
        Boundary prev = null;
        for (Boundary b : STARTS) {
            LocalDate start = LocalDate.of(2026, b.month(), b.day());
            assertEquals(b.name(), SolarTerm.current(start).term().name(),
                    start + " 应命中 " + b.name());
            if (prev != null) {
                assertEquals(prev.name(), SolarTerm.current(start.minusDays(1)).term().name(),
                        start.minusDays(1) + " 应仍是 " + prev.name());
            }
            prev = b;
        }
    }

    @Test
    @DisplayName("1 月 1 日按新一年的小寒计（与镜像 currentTerm 的「取不到就落 TERMS[0]」同结果），下一节气大寒")
    void earlyJanuaryFallsBackToFirstTerm() {
        SolarTerm.Current c = SolarTerm.current(LocalDate.of(2027, 1, 1));
        assertEquals("小寒", c.term().name());
        assertEquals("大寒", c.nextName());
        assertEquals("冬", c.term().seasonLabel());
        // 12 月 31 日仍在冬至窗口内（12/22 起），与 1 月 1 日落回表头形成对照
        assertEquals("冬至", SolarTerm.current(LocalDate.of(2026, 12, 31)).term().name());
    }

    @Test
    @DisplayName("2026-11-02 是霜降 · 秋末进补，下一个立冬（本轮双侧实测读数）")
    void currentSeasonReadings() {
        SolarTerm.Current c = SolarTerm.current(LocalDate.of(2026, 11, 2));
        assertEquals("霜降", c.term().name());
        assertEquals("AUTUMN", c.term().season());
        assertEquals("秋", c.term().seasonLabel());
        assertEquals("秋末进补", c.term().theme());
        assertEquals("霜降进补，根茎与肉禽", c.term().tip());
        assertEquals("立冬", c.nextName());
        assertEquals("霜降 · 秋末进补", SolarTerm.displayName(c));
    }

    @Test
    @DisplayName("来源标记常量与前端采纳时写入的字面量一致")
    void sourceLiteral() {
        assertEquals("solar-term", SolarTerm.SOURCE_SOLAR_TERM);
    }
}
