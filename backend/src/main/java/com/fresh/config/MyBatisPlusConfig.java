package com.fresh.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.core.handlers.MetaObjectHandler;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.InnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.reflection.MetaObject;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * MyBatis-Plus 配置：
 * 1. 自动填充：insert 时填充 createdAt/updatedAt，update 时填充 updatedAt；
 * 2. 分页拦截器：让 selectPage 真正分页并执行 count（否则 total 恒为 0）。
 * 注意：MyBatis-Plus 3.5.7+ 的签名为 insertFill(MetaObject)，
 * 旧版 insertFill(TableInfo, Object) 已被移除。
 */
@Configuration
public class MyBatisPlusConfig {

    /** 分页插件（必须，否则 selectPage 不注入 LIMIT / 不跑 count） */
    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        // size<0 时 PaginationInnerInterceptor 会整体跳过分页（无 LIMIT、不跑 count），
        // 等于匿名可 ?size=-1 拉全表；分页前统一钳到合法区间
        interceptor.addInnerInterceptor(new InnerInterceptor() {
            @Override
            public void beforeQuery(Executor executor, MappedStatement ms, Object parameter,
                                    RowBounds rowBounds, ResultHandler resultHandler, BoundSql boundSql) {
                if (parameter instanceof IPage<?> ip) {
                    clampPage(ip);
                } else if (parameter instanceof Map<?, ?> map) {
                    for (Object v : map.values()) {
                        if (v instanceof IPage<?> ip) clampPage(ip);
                    }
                }
            }
        });
        PaginationInnerInterceptor pagination = new PaginationInnerInterceptor(DbType.MYSQL);
        // size 由客户端传入，不设上限时 /api/products?size=100000 会拉全表并放大响应体
        pagination.setMaxLimit(100L);
        interceptor.addInnerInterceptor(pagination);
        return interceptor;
    }

    private static void clampPage(IPage<?> page) {
        if (page.getSize() < 1) page.setSize(10);
        else if (page.getSize() > 100) page.setSize(100);
    }

    @Bean
    public MetaObjectHandler metaObjectHandler() {
        return new MetaObjectHandler() {
            @Override
            public void insertFill(MetaObject metaObject) {
                this.strictInsertFill(metaObject, "createdAt", LocalDateTime::now, LocalDateTime.class);
                this.strictInsertFill(metaObject, "updatedAt", LocalDateTime::now, LocalDateTime.class);
            }

            @Override
            public void updateFill(MetaObject metaObject) {
                this.strictUpdateFill(metaObject, "updatedAt", LocalDateTime::now, LocalDateTime.class);
            }
        };
    }
}
