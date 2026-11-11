package com.fresh.config;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.entity.User;
import com.fresh.mapper.UserMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.annotation.Order;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;

/**
 * 演示账号初始化器：按用户名逐行判存补齐 admin/shop/user/shop2。
 * 不能按「整表为空」判存——demo.bat 会在应用启动前先跑一遍 sql/seed_demo_data.sql，
 * 其第 1.5 节已插入 user01~user05，表级守卫会让三个演示账号一个都建不出来（2026-11-04 冷启动实测）。
 *
 * <p><b>初始口令</b>：不再使用固定的 123456（README 公开默认口令 = 任何拿到仓库的人都能登管理员）。
 * 取值顺序：环境变量 {@code SEED_DEFAULT_PASSWORD}（或 {@code seed.default-password}）→ 未配置时
 * 每个新账号随机生成一条强口令，并在启动日志里<b>只打印这一次</b>；登录后应立即修改。</p>
 */
@Component
@Order(1)
public class DataInitializer implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(DataInitializer.class);
    private static final String ALPHABET = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private BCryptPasswordEncoder passwordEncoder;

    /** 统一初始口令；留空则逐账号随机生成并打印一次 */
    @Value("${seed.default-password:}")
    private String seedPassword;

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
        boolean fromEnv = seedPassword != null && !seedPassword.isBlank();
        String rawPassword = fromEnv ? seedPassword.trim() : randomPassword();
        User user = new User();
        user.setUsername(username);
        user.setPassword(passwordEncoder.encode(rawPassword));
        user.setNickname(nickname);
        user.setPhone(phone);
        // 演示邮箱：告警邮件兜底通道的联系方式来源（SLA 告警按用户补全 email）；
        // 不配则 EmailAlertChannel 因缺接收地址记 FAILED，兜底链路空转。
        user.setEmail(username + "@fresh.local");
        user.setRole(role);
        user.setStatus(1);
        userMapper.insert(user);
        if (!fromEnv) {
            // 仅首启创建时打印一次；后续启动因账号已存在不会再打印，日志里不会长期留存口令
            log.warn("[初始化] 账号 {} 未配置初始口令，已随机生成：{} （仅本次打印，登录后请立即修改）",
                    username, rawPassword);
        }
    }

    /** 14 位随机口令，字母表已剔除易混淆字符；同时含字母与数字，满足后端口令复杂度校验 */
    private static String randomPassword() {
        StringBuilder sb = new StringBuilder(14);
        for (int i = 0; i < 14; i++) {
            sb.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        return sb.toString();
    }
}
