package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.common.BizException;
import com.fresh.dto.NotificationVO;
import com.fresh.entity.Notification;
import com.fresh.mapper.NotificationMapper;
import com.fresh.service.NotificationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 站内信通知服务实现。
 */
@Service
public class NotificationServiceImpl implements NotificationService {

    @Autowired
    private NotificationMapper notificationMapper;

    /**
     * 5 参版本同样标注事务：外部调用走代理进入本方法，随后 self-invocation 调 6 参版本会加入
     * 当前事务；原先只有 6 参标注，经 5 参进入的调用事务注解被自调用吞掉。
     */
    @Override
    @Transactional
    public void create(Long userId, String type, String title, String content, String bizNo) {
        create(userId, type, title, content, bizNo, null);
    }

    @Override
    @Transactional
    public void create(Long userId, String type, String title, String content, String bizNo, String link) {
        createOnce(userId, type, title, content, bizNo, link);
    }

    @Override
    @Transactional
    public boolean createOnce(Long userId, String type, String title, String content, String bizNo, String link) {
        if (userId == null) {
            return false;
        }
        if (bizNo != null) {
            Long existed = notificationMapper.selectCount(new LambdaQueryWrapper<Notification>()
                    .eq(Notification::getBizNo, bizNo));
            if (existed != null && existed > 0) {
                return false;
            }
        }
        Notification n = new Notification();
        n.setUserId(userId);
        n.setType(type);
        n.setTitle(title);
        n.setContent(content);
        n.setReadFlag(0);
        n.setBizNo(bizNo);
        n.setLink(link);
        try {
            notificationMapper.insert(n);
            return true;
        } catch (DuplicateKeyException ignored) {
            // 并发下唯一键兜底
            return false;
        }
    }

    @Override
    public boolean existsByBizNo(String bizNo) {
        if (bizNo == null) {
            return false;
        }
        Long existed = notificationMapper.selectCount(new LambdaQueryWrapper<Notification>()
                .eq(Notification::getBizNo, bizNo));
        return existed != null && existed > 0;
    }

    @Override
    @Transactional
    public void replaceByBizNo(Long userId, String type, String title, String content, String bizNo, String link) {
        // R-15（口径已确认）：同订单多次驳回只留最新一条——删除旧通知后重新插入，
        // readFlag 置 0，确保用户未读列表看到的是最新一次驳回结果而非首次。
        if (userId == null || bizNo == null) {
            return;
        }
        notificationMapper.delete(new LambdaQueryWrapper<Notification>()
                .eq(Notification::getBizNo, bizNo));
        Notification n = new Notification();
        n.setUserId(userId);
        n.setType(type);
        n.setTitle(title);
        n.setContent(content);
        n.setReadFlag(0);
        n.setBizNo(bizNo);
        n.setLink(link);
        try {
            notificationMapper.insert(n);
        } catch (DuplicateKeyException ignored) {
            // 并发下唯一键兜底：另一线程刚插入同 bizNo，保留其内容即可
        }
    }

    @Override
    public List<NotificationVO> list(Long userId, Boolean unreadOnly, int limit) {
        return list(userId, unreadOnly, null, limit);
    }

    @Override
    public List<NotificationVO> list(Long userId, Boolean unreadOnly, String type, int limit) {
        LambdaQueryWrapper<Notification> wrapper = new LambdaQueryWrapper<Notification>()
                .eq(Notification::getUserId, userId)
                .orderByDesc(Notification::getCreatedAt)
                .last("limit " + Math.max(1, Math.min(limit, 100)));
        if (Boolean.TRUE.equals(unreadOnly)) {
            wrapper.eq(Notification::getReadFlag, 0);
        }
        if (type != null && !type.isBlank()) {
            wrapper.eq(Notification::getType, type);
        }
        return notificationMapper.selectList(wrapper).stream().map(n -> {
            NotificationVO vo = new NotificationVO();
            vo.setId(n.getId());
            vo.setType(n.getType());
            vo.setTitle(n.getTitle());
            vo.setContent(n.getContent());
            vo.setReadFlag(n.getReadFlag());
            vo.setLink(n.getLink());
            vo.setBizNo(n.getBizNo());
            vo.setCreatedAt(n.getCreatedAt());
            return vo;
        }).toList();
    }

    @Override
    public int unreadCount(Long userId) {
        Long count = notificationMapper.selectCount(new LambdaQueryWrapper<Notification>()
                .eq(Notification::getUserId, userId)
                .eq(Notification::getReadFlag, 0));
        return count == null ? 0 : count.intValue();
    }

    @Override
    @Transactional
    public void markRead(Long id, Long userId) {
        int rows = notificationMapper.update(null, new LambdaUpdateWrapper<Notification>()
                .eq(Notification::getId, id)
                .eq(Notification::getUserId, userId)
                .set(Notification::getReadFlag, 1));
        if (rows == 0) {
            throw new BizException("通知不存在或无权操作");
        }
    }

    @Override
    @Transactional
    public int markAllRead(Long userId) {
        // 必须带 userId 条件，否则会越权改到他人通知
        return notificationMapper.update(null, new LambdaUpdateWrapper<Notification>()
                .eq(Notification::getUserId, userId)
                .eq(Notification::getReadFlag, 0)
                .set(Notification::getReadFlag, 1));
    }
}
