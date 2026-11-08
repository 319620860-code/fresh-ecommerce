package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.common.BizException;
import com.fresh.common.JwtUtils;
import com.fresh.common.TokenBlacklist;
import com.fresh.entity.PointsLedger;
import com.fresh.entity.User;
import com.fresh.mapper.PointsLedgerMapper;
import com.fresh.mapper.UserMapper;
import com.fresh.service.UserService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.UUID;

@Service
public class UserServiceImpl implements UserService {

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private BCryptPasswordEncoder passwordEncoder;

    @Autowired
    private JwtUtils jwtUtils;

    @Autowired
    private com.fresh.mapper.MerchantMapper merchantMapper;

    @Autowired
    private com.fresh.service.StoreDataQualityService storeDataQualityService;

    @Autowired
    private com.fresh.mapper.OrderMapper orderMapper;

    @Autowired
    private PointsLedgerMapper pointsLedgerMapper;

    /** 令牌黑名单：改密/找回密码后吊销该用户全部在飞令牌，防止旧 token 在有效期内继续可用（盗号改密场景） */
    @Autowired
    private TokenBlacklist tokenBlacklist;

    @Override
    @Transactional
    public Long register(String username, String password, String nickname, String phone, String role, String shopName) {
        Long count = userMapper.selectCount(
                new LambdaQueryWrapper<User>().eq(User::getUsername, username));
        if (count != null && count > 0) {
            throw new BizException("用户名已存在");
        }
        // 手机号唯一：注册阶段不做校验会留下同号多账号，登录时按手机号取第一条会串号
        String normalizedPhone = StringUtils.hasText(phone) ? phone.trim() : null;
        if (normalizedPhone != null && !listByPhone(normalizedPhone).isEmpty()) {
            throw new BizException("该手机号已注册，请直接登录或找回密码");
        }
        boolean merchant = "MERCHANT".equals(role);
        User user = new User();
        user.setUsername(username);
        user.setPassword(passwordEncoder.encode(password));
        user.setNickname(StringUtils.hasText(nickname) ? nickname : username);
        user.setPhone(normalizedPhone);
        user.setRole(merchant ? "MERCHANT" : "USER");
        user.setStatus(1);
        userMapper.insert(user);

        // 商家入驻：自动创建「待审核」店铺档案，等待平台管理员审核
        if (merchant) {
            com.fresh.entity.Merchant m = new com.fresh.entity.Merchant();
            m.setUserId(user.getId());
            m.setShopName(StringUtils.hasText(shopName) ? shopName : (user.getNickname() + "的店铺"));
            m.setAuditStatus("PENDING");
            // 建档即做一次主数据体检：初始化 coord_status / data_checked_at（此时坐标通常为空）
            storeDataQualityService.applyToEntity(m);
            merchantMapper.insert(m);
        }
        return user.getId();
    }

    @Override
    public String login(String username, String password) {
        User user = getByUsername(username);
        // 手机号 + 密码登录：验证码登录自动注册的账号用户名为 sms_手机号，
        // 用户无须记忆系统用户名，直接用手机号即可登录
        if (user == null && username != null && username.matches("^1[3-9]\\d{9}$")) {
            java.util.List<User> byPhone = listByPhone(username);
            if (!byPhone.isEmpty()) {
                user = byPhone.get(0);
            }
        }
        if (user == null) {
            throw new BizException("用户名或密码错误");
        }
        if (user.getStatus() == null || user.getStatus() != 1) {
            // status: 0-禁用 1-正常 2-已注销（P3-4）
            if (user.getStatus() != null && user.getStatus() == 2) {
                throw new BizException("该账号已注销，如需继续使用请重新注册");
            }
            throw new BizException("账号已被禁用，请联系平台");
        }
        if (!passwordEncoder.matches(password, user.getPassword())) {
            throw new BizException("用户名或密码错误");
        }
        return jwtUtils.generateToken(user.getId(), user.getUsername(), user.getRole());
    }

    @Override
    public User getById(Long id) {
        return userMapper.selectById(id);
    }

    @Override
    public User getByUsername(String username) {
        return userMapper.selectOne(
                new LambdaQueryWrapper<User>().eq(User::getUsername, username));
    }

    @Override
    public User getByUsernameOrPhone(String usernameOrPhone) {
        User user = getByUsername(usernameOrPhone);
        if (user == null && usernameOrPhone != null && usernameOrPhone.matches("^1[3-9]\\d{9}$")) {
            // 与 login() 的手机号回退同口径：验证码自动注册账号用户名为 sms_手机号
            java.util.List<User> byPhone = listByPhone(usernameOrPhone);
            if (!byPhone.isEmpty()) {
                user = byPhone.get(0);
            }
        }
        return user;
    }

    @Override
    public List<User> listByPhone(String phone) {
        return userMapper.selectList(new LambdaQueryWrapper<User>().eq(User::getPhone, phone));
    }

    @Override
    public User getByEmail(String email) {
        if (!StringUtils.hasText(email)) {
            return null;
        }
        return userMapper.selectOne(new LambdaQueryWrapper<User>()
                .eq(User::getEmail, normalizeEmail(email)).last("limit 1"));
    }

    @Override
    public List<User> listByEmail(String email) {
        if (!StringUtils.hasText(email)) {
            return List.of();
        }
        return userMapper.selectList(new LambdaQueryWrapper<User>().eq(User::getEmail, normalizeEmail(email)));
    }

    @Override
    @Transactional
    public Long registerWithEmail(String username, String password, String nickname, String email) {
        Long count = userMapper.selectCount(
                new LambdaQueryWrapper<User>().eq(User::getUsername, username));
        if (count != null && count > 0) {
            throw new BizException("用户名已存在");
        }
        String normalized = normalizeEmail(email);
        if (!listByEmail(normalized).isEmpty()) {
            throw new BizException("该邮箱已被其他账号绑定");
        }
        User user = new User();
        user.setUsername(username);
        user.setPassword(passwordEncoder.encode(password));
        user.setNickname(StringUtils.hasText(nickname) ? nickname : username);
        user.setEmail(normalized);
        user.setRole("USER");
        user.setStatus(1);
        userMapper.insert(user);
        return user.getId();
    }

    @Override
    @Transactional
    public void bindEmail(Long userId, String email) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BizException("账号不存在");
        }
        String normalized = normalizeEmail(email);
        if (normalized.equals(user.getEmail())) {
            throw new BizException("该邮箱已是当前账号绑定邮箱");
        }
        List<User> owners = listByEmail(normalized);
        if (owners.stream().anyMatch(u -> !u.getId().equals(userId))) {
            throw new BizException("该邮箱已被其他账号绑定");
        }
        user.setEmail(normalized);
        userMapper.updateById(user);
    }

    private static String normalizeEmail(String email) {
        return email == null ? "" : email.trim().toLowerCase(java.util.Locale.ROOT);
    }

    @Override
    public String tokenFor(User user) {
        return jwtUtils.generateToken(user.getId(), user.getUsername(), user.getRole());
    }

    @Override
    @Transactional
    public void resetPassword(Long userId, String newPassword) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BizException("账号不存在");
        }
        if (passwordEncoder.matches(newPassword, user.getPassword())) {
            throw new BizException("新密码不能与旧密码相同");
        }
        user.setPassword(passwordEncoder.encode(newPassword));
        userMapper.updateById(user);
        // 吊销全部在飞令牌：找回密码意味着原凭证可能已泄露，旧 token 必须即时失效
        tokenBlacklist.revokeUser(userId);
    }

    @Override
    @Transactional
    public void changePassword(Long userId, String newPassword) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BizException("账号不存在");
        }
        if (passwordEncoder.matches(newPassword, user.getPassword())) {
            throw new BizException("新密码不能与旧密码相同");
        }
        user.setPassword(passwordEncoder.encode(newPassword));
        userMapper.updateById(user);
        // 吊销全部在飞令牌（含当前会话）：改密即全设备下线，重新登录后以新令牌访问
        tokenBlacklist.revokeUser(userId);
    }

    @Override
    @Transactional
    public void bindPhone(Long userId, String phone) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BizException("账号不存在");
        }
        if (phone.equals(user.getPhone())) {
            throw new BizException("该手机号已是当前账号绑定手机号");
        }
        // 手机号唯一绑定：已被其他账号占用的手机号不允许再绑（否则找回/登录无法唯一定位）
        List<User> owners = listByPhone(phone);
        if (owners.stream().anyMatch(u -> !u.getId().equals(userId))) {
            throw new BizException("该手机号已被其他账号绑定");
        }
        String oldPhone = user.getPhone();
        user.setPhone(phone);
        // 自动生成的用户名跟随新手机号：验证码注册账号用户名为 sms_旧手机号，
        // 换绑后若不同步，「个人中心-登录用户名」会显示过期号码并误导登录凭证
        if (("sms_" + oldPhone).equals(user.getUsername()) && getByUsername("sms_" + phone) == null) {
            user.setUsername("sms_" + phone);
        }
        userMapper.updateById(user);
    }

    @Override
    @Transactional
    public void deactivate(Long userId, String password) {
        doDeactivate(userId, password, true);
    }

    @Override
    @Transactional
    public void deactivateBySms(Long userId) {
        doDeactivate(userId, null, false);
    }

    private void doDeactivate(Long userId, String password, boolean requirePassword) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BizException("账号不存在");
        }
        if (user.getStatus() != null && user.getStatus() == 2) {
            throw new BizException("账号已注销，无需重复操作");
        }
        if (requirePassword && (!StringUtils.hasText(password) || !passwordEncoder.matches(password, user.getPassword()))) {
            throw new BizException("密码不正确，无法注销账号");
        }
        // 进行中的订单必须先结束：注销后无法登录，售后/退款/收货都会断链
        Long active = orderMapper.selectCount(new LambdaQueryWrapper<com.fresh.entity.Order>()
                .eq(com.fresh.entity.Order::getUserId, userId)
                .in(com.fresh.entity.Order::getStatus, "CREATED", "PAID", "SHIPPED", "DELIVERED"));
        if (active != null && active > 0) {
            throw new BizException("您还有 " + active + " 笔进行中的订单，请先完成或取消后再注销");
        }
        // 商家身份：店铺同步停业，避免已注销账号的店铺继续接单
        com.fresh.entity.Merchant merchant = merchantMapper.selectOne(
                new LambdaQueryWrapper<com.fresh.entity.Merchant>()
                        .eq(com.fresh.entity.Merchant::getUserId, userId).last("limit 1"));
        if (merchant != null) {
            merchant.setAuditStatus("DISABLED");
            merchantMapper.updateById(merchant);
        }
        // 匿名化（updateById 会忽略 null，故用 UpdateWrapper 显式置空）：
        // 手机号释放可被新账号绑定；用户名加 del_ 前缀释放原用户名；密码置随机串，
        // 即使绕过状态校验也无法再登录；积分/成长值随账号一并放弃。
        // 积分清零前必须补一条 DEDUCT 流水，否则账本净额与 user.points 永久不平。
        long remainingPoints = user.getPoints() == null ? 0L : user.getPoints();
        if (remainingPoints > 0) {
            PointsLedger clearLedger = new PointsLedger();
            clearLedger.setUserId(userId);
            clearLedger.setChangeType("DEDUCT");
            clearLedger.setPoints((int) remainingPoints);
            clearLedger.setBalance(0);
            clearLedger.setBizNo("DEACTIVATE:" + userId);
            clearLedger.setRemark("账号注销，剩余积分清零");
            clearLedger.setCreatedAt(java.time.LocalDateTime.now());
            pointsLedgerMapper.insert(clearLedger);
        }
        String anonName = "del_" + userId + "_"
                + UUID.randomUUID().toString().replaceAll("-", "").substring(0, 6);
        userMapper.update(null, new LambdaUpdateWrapper<User>()
                .eq(User::getId, userId)
                .set(User::getStatus, 2)
                .set(User::getDeactivatedAt, java.time.LocalDateTime.now())
                .set(User::getPhone, null)
                .set(User::getEmail, null)
                .set(User::getAvatar, null)
                .set(User::getNickname, "已注销用户")
                .set(User::getUsername, anonName)
                .set(User::getPassword, passwordEncoder.encode(UUID.randomUUID().toString()))
                .set(User::getPoints, 0L)
                .set(User::getGrowth, 0));
        // 吊销全部在飞令牌：注销请求返回后旧 token 立即失效
        tokenBlacklist.revokeUser(userId);
    }
}
