package com.fresh.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.fresh.entity.PrivacyAuditLog;
import org.apache.ibatis.annotations.Mapper;

/** 隐私明文查看审计 Mapper */
@Mapper
public interface PrivacyAuditLogMapper extends BaseMapper<PrivacyAuditLog> {
}
