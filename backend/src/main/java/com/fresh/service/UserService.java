package com.fresh.service;

import com.fresh.entity.User;

import java.util.List;

/**
 * 用户服务：注册 / 登录 / 查询 / 验证码相关。
 */
public interface UserService {

    /**
     * 注册。role 支持 USER（消费者，默认）与 MERCHANT（商家入驻）；
     * role=MERCHANT 时自动创建一条「待审核（PENDING）」的店铺档案。
     *
     * @return 新用户 ID
     */
    Long register(String username, String password, String nickname, String phone, String role, String shopName);

    /**
     * 登录校验
     *
     * @return JWT token
     */
    String login(String username, String password);

    /** 按 ID 查询 */
    User getById(Long id);

    /** 按用户名查询 */
    User getByUsername(String username);

    /** 按用户名或手机号查询（与 login 的「手机号+密码」回退同口径，供登录后组装 VO） */
    User getByUsernameOrPhone(String usernameOrPhone);

    /** 按手机号查询（可能多个，演示账号共享手机号时用于选择） */
    List<User> listByPhone(String phone);

    /** 按邮箱查询（邮箱登录/绑定唯一性校验） */
    User getByEmail(String email);

    /** 按邮箱查询全部账号（历史数据可能重复，登录时用于判断歧义） */
    List<User> listByEmail(String email);

    /** 邮箱验证码登录自动注册：创建消费者账号并直接写入邮箱 */
    Long registerWithEmail(String username, String password, String nickname, String email);

    /** 绑定/更换邮箱（验证码已在控制器层校验）；已被其他账号占用时拒绝 */
    void bindEmail(Long userId, String email);

    /** 为指定用户签发 token（验证码登录/找回后使用） */
    String tokenFor(User user);

    /** 验证码重置密码（手机号唯一时才可重置，多账号需先选账号） */
    void resetPassword(Long userId, String newPassword);

    /** 修改密码（登录态） */
    void changePassword(Long userId, String newPassword);

    /**
     * 绑定/更换手机号（登录态，验证码已在控制器层校验）。
     * 手机号唯一绑定：已被其他账号占用的手机号会被拒绝。
     */
    void bindPhone(Long userId, String phone);

    /**
     * 注销账号（P3-4，个保法「删除权」）。
     *
     * <p>校验密码 + 无进行中订单后执行：status 置 2、手机号/邮箱/头像清空（释放绑定）、
     * 用户名加 {@code del_} 前缀改为匿名标识（释放原用户名）、密码置随机串、积分成长值清零，
     * 并吊销该用户全部在飞令牌。交易凭证按法定年限保留，但不再关联可识别身份。</p>
     *
     * @param password 当前密码（二次确认，防止他人持手机操作）
     */
    void deactivate(Long userId, String password);

    /**
     * 短信验证码注销：供验证码登录且未设置过密码的账号使用（其初始密码为随机串，本人无从知晓）。
     * CHANGE 场景验证码已由控制器层校验通过；其余校验与 {@link #deactivate} 一致。
     */
    void deactivateBySms(Long userId);
}
