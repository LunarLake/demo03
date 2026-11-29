package com.wyc.demo03.integration;

import cn.hutool.crypto.digest.BCrypt;
import com.wyc.demo03.controller.ProfileController;
import com.wyc.demo03.entity.User;
import com.wyc.demo03.mapper.UserMapper;
import com.wyc.demo03.service.UserService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles({"local", "test"})
class ProfileConcurrencyTest {

    private static final String OLD_PASSWORD = "old-profile-password";
    private static final String ORIGINAL_EMAIL = "old@example.com";
    private static final String PASSWORD_UPDATED = "密码修改成功";
    private static final String PASSWORD_CONFLICT = "密码已被修改，请使用当前密码重试！";

    @Autowired private UserService userService;
    @Autowired private UserMapper userMapper;
    @Autowired private ProfileController profileController;
    @Autowired private PlatformTransactionManager transactionManager;

    private User user;

    @BeforeEach
    void createAccount() {
        user = new User();
        user.setUsername("profile-" + UUID.randomUUID());
        user.setName("原姓名");
        user.setEmail(ORIGINAL_EMAIL);
        user.setPassword(OLD_PASSWORD);
        userService.register(user);
    }

    @AfterEach
    void deleteAccount() {
        if (user != null && user.getId() != null) {
            userMapper.deleteById(user.getId());
        }
    }

    @Test
    void concurrentProfileAndPasswordUpdatesBothPersist() throws Exception {
        String newPassword = "next-profile-password";
        List<String> results = changeFromSameSnapshot(
                () -> userService.updateProfile(user.getId(), "新姓名", "new@example.com"),
                () -> userService.changePassword(user.getId(), OLD_PASSWORD, newPassword));

        assertEquals(List.of("success", "success"), results);
        User saved = userMapper.selectById(user.getId());
        assertEquals("新姓名", saved.getName());
        assertEquals("new@example.com", saved.getEmail());
        assertEquals(user.getUsername(), saved.getUsername());
        assertEquals(user.getRole(), saved.getRole());
        assertTrue(BCrypt.checkpw(newPassword, saved.getPassword()));
    }

    @Test
    void concurrentPasswordUpdatesWithSameOldPasswordHaveOneWinner() throws Exception {
        String firstPassword = "first-new-password";
        String secondPassword = "second-new-password";
        List<String> messages = changeFromSameSnapshot(
                () -> changePassword(firstPassword),
                () -> changePassword(secondPassword));

        assertEquals(Set.of(PASSWORD_UPDATED, PASSWORD_CONFLICT), Set.copyOf(messages));
        String winnerPassword = PASSWORD_UPDATED.equals(messages.get(0)) ? firstPassword : secondPassword;
        assertTrue(BCrypt.checkpw(winnerPassword, userMapper.selectById(user.getId()).getPassword()));
    }

    @Test
    void omittedEmailIsPreservedAndExplicitEmptyEmailClearsIt() {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("Id", user.getId());
        session.setAttribute("email", ORIGINAL_EMAIL);

        profileController.updateProfile("新姓名", null, session, new RedirectAttributesModelMap());
        assertEquals(ORIGINAL_EMAIL, userMapper.selectById(user.getId()).getEmail());
        assertEquals(ORIGINAL_EMAIL, session.getAttribute("email"));
        assertEquals("新姓名", session.getAttribute("name"));

        profileController.updateProfile("新姓名", "", session, new RedirectAttributesModelMap());
        assertEquals("", userMapper.selectById(user.getId()).getEmail());
        assertEquals("", session.getAttribute("email"));
    }

    private String changePassword(String newPassword) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("Id", user.getId());
        var redirect = new RedirectAttributesModelMap();
        assertEquals("redirect:/profile",
                profileController.changePassword(OLD_PASSWORD, newPassword, newPassword, session, redirect));
        return (String) redirect.getFlashAttributes().get("info");
    }

    private List<String> changeFromSameSnapshot(Supplier<String> first, Supplier<String> second) throws Exception {
        var transaction = new TransactionTemplate(transactionManager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        var snapshotsReady = new CyclicBarrier(2);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<String> firstResult = executor.submit(() -> change(transaction, snapshotsReady, first));
            Future<String> secondResult = executor.submit(() -> change(transaction, snapshotsReady, second));
            return List.of(firstResult.get(15, TimeUnit.SECONDS), secondResult.get(15, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
            executor.awaitTermination(10, TimeUnit.SECONDS);
        }
    }

    private String change(TransactionTemplate transaction, CyclicBarrier snapshotsReady, Supplier<String> action) {
        return transaction.execute(status -> {
            // 两条事务先固定各自的旧快照，确保读到旧密码后再竞争写入。
            assertEquals(user.getPassword(), userMapper.selectById(user.getId()).getPassword());
            assertDoesNotThrow(() -> {
                snapshotsReady.await(10, TimeUnit.SECONDS);
            });
            return action.get();
        });
    }
}
