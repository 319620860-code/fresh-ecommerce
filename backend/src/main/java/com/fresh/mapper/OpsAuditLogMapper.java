package com.fresh.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.fresh.entity.OpsAuditLog;
import org.apache.ibatis.annotations.Mapper;

/** 平台操作审计 Mapper */
@Mapper
public interface OpsAuditLogMapper extends BaseMapper<OpsAuditLog> {
}
