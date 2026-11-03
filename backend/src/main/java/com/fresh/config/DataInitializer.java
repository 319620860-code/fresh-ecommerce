package com.fresh.config;

import com.fresh.entity.User;
import com.fresh.mapper.UserMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.CommandLineRunner;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * 演示数据初始化器：首次启动（user 表为空）时创建三个演示账号，密码均为 123456。
 * 后续商品/商家/秒杀等演示数据在对应模块就绪后由各自的初始化器或 SQL 脚本补充。
 */
@Component
public class DataInitializer implements CommandLineRunner {

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private BCryptPasswordEncoder passwordEncoder;

    @Override
    public void run(String... args) {
        Long count = userMapper.selectCount(null);
        if (count != null && count > 0) {
            return;
        }
        // 演示账号分配唯一手机号：避免多账号共用同一手机号，削弱「找回密码手机号归属校验」效力（见 BUG-01 后续建议）
        createUser("admin", "平台管理员", "ADMIN", "13800000001");
        createUser("shop", "优选生鲜旗舰店", "MERCHANT", "13800000002");
        createUser("user", "鲜达用户", "USER", "13800000003");
        // 冷启动扶持演示店：入驻时间由 DemoDataInitializer 刷新为「昨天」，用于新店加权/角标演示
        createUser("shop2", "山语鲜果新店", "MERCHANT", "13800000004");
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
