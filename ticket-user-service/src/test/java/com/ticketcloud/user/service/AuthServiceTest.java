package com.ticketcloud.user.service;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.user.dto.LoginResponse;
import com.ticketcloud.user.dto.RegisterRequest;
import com.ticketcloud.user.entity.Account;
import com.ticketcloud.user.entity.User;
import com.ticketcloud.user.mapper.AccountMapper;
import com.ticketcloud.user.mapper.UserMapper;
import com.ticketcloud.user.security.JwtUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * 不连库、不连网、不起 Spring 容器 —— mapper 全部 mock。
 */
class AuthServiceTest {

    private UserMapper userMapper;
    private AccountMapper accountMapper;
    private RbacService rbacService;
    private AuthService authService;

    private static final String SECRET = "ticket-cloud-local-dev-secret-key-please-change-in-production";

    @BeforeEach
    void setUp() {
        userMapper = mock(UserMapper.class);
        accountMapper = mock(AccountMapper.class);
        rbacService = mock(RbacService.class);
        authService = new AuthService(
                userMapper,
                accountMapper,
                new JwtUtil(SECRET, 120),
                new BCryptPasswordEncoder(),
                rbacService,
                new BigDecimal("1000.00"));
    }

    @Test
    void register_rejects_duplicate_username() {
        when(userMapper.selectCount(any())).thenReturn(1L);

        RegisterRequest req = new RegisterRequest();
        req.setUsername("alice");
        req.setPassword("123456");

        BusinessException e = assertThrows(BusinessException.class, () -> authService.register(req));
        assertTrue(e.getMessage().contains("已被占用"));
        // 重名时绝不能落库
        verify(userMapper, never()).insert(any(User.class));
    }

    @Test
    void register_hashes_password_and_creates_account_with_initial_balance() {
        when(userMapper.selectCount(any())).thenReturn(0L);

        RegisterRequest req = new RegisterRequest();
        req.setUsername("carol");
        req.setPassword("plain123");
        req.setNickname("卡罗尔");

        authService.register(req);

        ArgumentCaptor<User> userCaptor = ArgumentCaptor.forClass(User.class);
        verify(userMapper).insert(userCaptor.capture());
        User saved = userCaptor.getValue();
        assertEquals("carol", saved.getUsername());
        // 明文绝不能入库
        assertNotEquals("plain123", saved.getPassword());
        assertTrue(saved.getPassword().startsWith("$2"));   // BCrypt 前缀

        ArgumentCaptor<Account> accountCaptor = ArgumentCaptor.forClass(Account.class);
        verify(accountMapper).insert(accountCaptor.capture());
        Account account = accountCaptor.getValue();
        assertEquals(new BigDecimal("1000.00"), account.getBalance());
        assertEquals(BigDecimal.ZERO, account.getFrozenBalance());
    }

    @Test
    void register_defaults_nickname_to_username_when_absent() {
        when(userMapper.selectCount(any())).thenReturn(0L);

        RegisterRequest req = new RegisterRequest();
        req.setUsername("erin");
        req.setPassword("123456");

        authService.register(req);

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userMapper).insert(captor.capture());
        assertEquals("erin", captor.getValue().getNickname());
    }

    @Test
    void login_rejects_wrong_password() {
        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
        User u = new User();
        u.setId(1L);
        u.setUsername("alice");
        u.setStatus(1);
        u.setPassword(encoder.encode("correct"));
        when(userMapper.selectOne(any())).thenReturn(u);

        BusinessException e = assertThrows(BusinessException.class,
                () -> authService.login("alice", "wrong"));
        // 用户名错和密码错的提示必须一致，否则等于给攻击者做了用户名枚举
        assertTrue(e.getMessage().contains("用户名或密码错误"));
    }

    @Test
    void login_rejects_unknown_username_with_the_same_message() {
        when(userMapper.selectOne(any())).thenReturn(null);

        BusinessException e = assertThrows(BusinessException.class,
                () -> authService.login("nobody", "whatever"));
        assertTrue(e.getMessage().contains("用户名或密码错误"));
    }

    @Test
    void login_issues_token_carrying_user_id() {
        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
        User u = new User();
        u.setId(7L);
        u.setUsername("alice");
        u.setNickname("爱丽丝");
        u.setStatus(1);
        u.setPassword(encoder.encode("123456"));
        when(userMapper.selectOne(any())).thenReturn(u);
        when(rbacService.roleCodesOf(7L)).thenReturn(List.of("SUPER_ADMIN"));

        LoginResponse resp = authService.login("alice", "123456");

        assertEquals(7L, resp.getUserId());
        assertEquals("alice", resp.getUsername());
        assertEquals(List.of("SUPER_ADMIN"), resp.getRoles());
        assertTrue(resp.getPermissions().contains("movie:read"));
        assertNotNull(resp.getToken());

        JwtUtil jwtUtil = new JwtUtil(SECRET, 120);
        assertEquals("7", jwtUtil.parse(resp.getToken()).getSubject());
    }

    @Test
    void login_rejects_disabled_account() {
        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
        User u = new User();
        u.setId(9L);
        u.setUsername("frozen");
        u.setStatus(0);                       // 已禁用
        u.setPassword(encoder.encode("123456"));
        when(userMapper.selectOne(any())).thenReturn(u);

        BusinessException e = assertThrows(BusinessException.class,
                () -> authService.login("frozen", "123456"));
        assertFalse(e.getMessage().contains("密码"));
    }

    @Test
    void get_profile_rejects_unknown_user() {
        when(userMapper.selectById(999L)).thenReturn(null);

        assertThrows(BusinessException.class, () -> authService.getProfile(999L));
    }

    @Test
    void get_profile_returns_basic_fields() {
        User u = new User();
        u.setId(1L);
        u.setUsername("alice");
        u.setNickname("爱丽丝");
        u.setPhone("13800000001");
        when(userMapper.selectById(1L)).thenReturn(u);

        var p = authService.getProfile(1L);
        assertEquals("alice", p.getUsername());
        assertEquals("爱丽丝", p.getNickname());
    }
}
