package com.fresh.config;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.entity.User;
import com.fresh.mapper.UserMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.annotation.Order;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * 演示账号初始化器：按用户名逐行判存补齐 admin/shop/user/shop2，密码均为 123456。
 * 不能按「整表为空」判存——demo.bat 会在应用启动前先跑一遍 sql/seed_demo_data.sql，
 * 其第 1.5 节已插入 user01~user05，表级守卫会让三个演示账号一个都建不出来（2026-11-04 冷启动实测）。
 */
@Component
@Order(1)
public class DataInitializer implements CommandLineRunner {

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private BCryptPasswordEncoder passwordEncoder;

    @Override
    public void run(String... args) {
        // 演示账号分配唯一手机号：避免多账号共用同一手机号，削弱「找回密码手机号归属校验」效力（见 BUG-01 后续建议）
        createUserIfMissing("admin", "平台管理员", "ADMIN", "13800000001");
        createUserIfMissing("shop", "优选生鲜旗舰店", "MERCHANT", "13800000002");
        createUserIfMissing("user", "鲜达用户", "USER", "13800000003");
        // 冷启动扶持演示店：入驻时间由 DemoDataInitializer 刷新为「昨天」，用于新店加权/角标演示
        createUserIfMissing("shop2", "山语鲜果新店", "MERCHANT", "13800000004");
    }

    private void createUserIfMissing(String username, String nickname, String role, String phone) {
        Long exists = userMapper.selectCount(new LambdaQueryWrapper<User>().eq(User::getUsername, username));
        if (exists != null && exists > 0) {
            return;
        }
        createUser(username, nickname, role, phone);
    }

    private void createUser(String username, String nickname, String role, String phone) {
        User user = new User();
        user.setUsername(username);
        user.setPassword(passwordEncoder.encode("123456"));
        user.setNickname(nickname);
        user.setPhone(phone);
        // 演示邮箱：告警邮件兜底通道的联系方式来源（SLA 告警按用户补全 email）；
        // 不配则 EmailAlertChannel 因缺接收地址记 FAILED，兜底链路空转。
        user.setEmail(username + "@fresh.local");
        user.setRole(role);
        user.setStatus(1);
        userMapper.insert(user);
    }
}
