package com.fresh.controller;

import com.fresh.common.BizException;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.MemberInfoVO;
import com.fresh.service.MemberService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 会员与积分接口（需登录）。
 */
@RestController
@RequestMapping("/api/member")
public class MemberController {

    @Autowired
    private MemberService memberService;

    /** 会员中心信息：等级 / 折扣率 / 积分 / 成长值 / 升级进度 */
    @GetMapping("/info")
    public Result<MemberInfoVO> info() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BizException("请先登录");
        }
        return Result.success(memberService.getMemberInfo(userId));
    }

    /** 积分流水（分页，按时间倒序） */
    @GetMapping("/points/ledger")
    public Result<Map<String, Object>> pointsLedger(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BizException("请先登录");
        }
        return Result.success(memberService.pointsLedger(userId, page, size));
    }

    /** 每日签到状态 */
    @GetMapping("/checkin")
    public Result<Map<String, Object>> checkinStatus() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BizException("请先登录");
        }
        return Result.success(memberService.checkinStatus(userId));
    }

    /** 每日签到（+5 积分，按天幂等） */
    @PostMapping("/checkin")
    public Result<Map<String, Object>> checkin() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BizException("请先登录");
        }
        return Result.success(memberService.checkin(userId));
    }

    /** 电子会员卡（会员号 + 条码 + 权益） */
    @GetMapping("/card")
    public Result<Map<String, Object>> card() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BizException("请先登录");
        }
        return Result.success(memberService.memberCard(userId));
    }
}
