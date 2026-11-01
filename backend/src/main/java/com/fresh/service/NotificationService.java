package com.fresh.service;

import com.fresh.dto.NotificationVO;

import java.util.List;

/**
 * 站内信通知服务。
 *
 * <p>所有方法均以 {@code userId} 为隔离边界：调用方只能读写自己的通知，
 * userId 一律由服务端从登录态（UserContext）获取，不接受前端传入。</p>
 */
public interface NotificationService {

    /** 发送站内信（bizNo 幂等：已存在相同 bizNo 则跳过） */
    void create(Long userId, String type, String title, String content, String bizNo);

    /** 发送站内信（带点击跳转路由） */
    void create(Long userId, String type, String title, String content, String bizNo, String link);

    /** 发送站内信（bizNo 幂等）并返回是否真正新建：已存在同 bizNo 时返回 false */
    boolean createOnce(Long userId, String type, String title, String content, String bizNo, String link);

    /** 某业务动作是否已经通知过（用于把「已通知」当作副作用的幂等闸门，如超时退运费） */
    boolean existsByBizNo(String bizNo);

    /**
     * 按 bizNo「替换式」发送：同 bizNo 只保留最新一条（R-15 口径，产品已确认）——
     * 先删旧通知再插入新通知（readFlag 置 0，保证用户看到最新一次结果）。
     * 适用于「同一业务对象的结果会多次变化，历史内容无需留痕」的场景（如退款驳回通知）。
     */
    void replaceByBizNo(Long userId, String type, String title, String content, String bizNo, String link);

    /** 通知列表（unreadOnly=true 仅未读） */
    List<NotificationVO> list(Long userId, Boolean unreadOnly, int limit);

    /** 通知列表（可按类型过滤） */
    List<NotificationVO> list(Long userId, Boolean unreadOnly, String type, int limit);

    /** 未读数 */
    int unreadCount(Long userId);

    /** 标记已读（校验归属） */
    void markRead(Long id, Long userId);

    /** 全部标记已读，返回受影响条数 */
    int markAllRead(Long userId);
}
