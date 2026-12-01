package com.wyc.demo03.service.impl;

import com.wyc.demo03.entity.CreditAccount;
import com.wyc.demo03.entity.CreditLog;
import com.wyc.demo03.mapper.CreditAccountMapper;
import com.wyc.demo03.mapper.CreditLogMapper;
import com.wyc.demo03.mapper.ReservationMapper;
import com.wyc.demo03.mapper.UserMapper;
import com.wyc.demo03.service.CreditService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class CreditServiceImpl implements CreditService {

    /** 30 日窗口：再犯加倍与"无爽约"加分都基于它。 */
    private static final int WINDOW_DAYS = 30;

    private final CreditAccountMapper creditAccountMapper;
    private final CreditLogMapper creditLogMapper;
    private final ReservationMapper reservationMapper;
    private final UserMapper userMapper;
    private final Clock clock;

    @Override
    public int scoreOf(Long userId) {
        if (userId == null) {
            return CreditAccount.INITIAL_SCORE;
        }
        CreditAccount account = creditAccountMapper.selectById(userId);
        if (account != null && account.getScore() != null) {
            return account.getScore();
        }
        ensureAccount(userId);
        return CreditAccount.INITIAL_SCORE;
    }

    @Override
    public CreditAccount accountOf(Long userId) {
        CreditAccount account = userId == null ? null : creditAccountMapper.selectById(userId);
        if (account != null) {
            return account;
        }
        ensureAccount(userId);
        CreditAccount fresh = new CreditAccount();
        fresh.setUserId(userId);
        fresh.setScore(CreditAccount.INITIAL_SCORE);
        fresh.setUpdatedAt(LocalDateTime.now(clock));
        return fresh;
    }

    @Override
    public List<Map<String, Object>> recentLogs(Long userId, int limit) {
        return creditLogMapper.findPage(userId, 0, Math.max(1, Math.min(limit, 200)));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean adjust(Long userId, CreditLog.Reason reason, Integer deltaOverride,
                          Long reservationId, Long appealId, String operator, String note) {
        // 旧扣分仍可按历史申诉对冲。
        if (userId == null || reason == null
                || (reason != CreditLog.Reason.APPEAL_REVOKE && userMapper.isAdministrator(userId))) {
            return false;
        }
        creditAccountMapper.ensureAndLock(userId);
        return adjustLocked(userId, reason, deltaOverride, reservationId, appealId, operator, note,
                LocalDateTime.now(clock));
    }

    private boolean adjustLocked(Long userId, CreditLog.Reason reason, Integer deltaOverride,
                                 Long reservationId, Long appealId, String operator, String note,
                                 LocalDateTime now) {
        int delta = deltaOverride != null ? deltaOverride : reason.defaultDelta();
        boolean doubled = reason.negative() && delta < 0
                && creditLogMapper.findRecentDeductionForUpdate(userId, reason.name(), now.minusDays(WINDOW_DAYS)) != null;
        if (doubled) {
            delta *= 2;
        }

        CreditLog entry = new CreditLog();
        entry.setUserId(userId);
        entry.setDelta(delta);
        entry.setReasonCode(reason.name());
        entry.setReservationId(reservationId);
        entry.setAppealId(appealId);
        entry.setOperator(operator == null || operator.isBlank() ? "SYSTEM" : operator);
        entry.setNote(note);
        entry.setCreatedAt(now);

        try {
            creditLogMapper.insert(entry);
        } catch (DuplicateKeyException e) {
            // 同一预约同一原因只能记一次（定时任务重复扫描、并发释放都靠这里兜底）
            log.debug("信用流水重复，已忽略：user={} reason={} reservation={}",
                    userId, reason.name(), reservationId);
            return false;
        }

        if (doubled) {
            CreditLog noteRow = new CreditLog();
            noteRow.setUserId(userId);
            noteRow.setDelta(0);
            noteRow.setReasonCode(CreditLog.Reason.REPEAT_DOUBLE.name());
            noteRow.setReservationId(reservationId);
            noteRow.setOperator(entry.getOperator());
            noteRow.setNote("30 日内同类问题再犯，本次扣分加倍（原 " + reason.defaultDelta() + " 分）");
            noteRow.setCreatedAt(now);
            try {
                creditLogMapper.insert(noteRow);
            } catch (DuplicateKeyException ignored) {
                // 注记写不进去不影响主流水，分数仍以账本重算为准
            }
        }

        recompute(userId, now);
        return true;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int awardCleanRecord(LocalDateTime now) {
        LocalDateTime since = now.minusDays(WINDOW_DAYS);
        // 重叠的发奖批次按同一顺序拿账户锁。
        List<Long> candidates = reservationMapper.findUsersFinishedSince(since).stream().sorted().toList();
        int awarded = 0;
        for (Long userId : candidates) {
            creditAccountMapper.ensureAndLock(userId);
            // 冷却期内已加过分或有负向流水，都不能发奖。
            if (creditLogMapper.findCleanAwardBlockerForUpdate(userId, since) != null) {
                continue;
            }
            if (adjustLocked(userId, CreditLog.Reason.CLEAN_30D, null, null, null, "SYSTEM",
                    "30 日内无爽约、无违规", now)) {
                awarded++;
            }
        }
        return awarded;
    }

    /** 账户已经由 ensureAndLock 建立，按当前账本重算缓存。 */
    private void recompute(Long userId, LocalDateTime now) {
        int raw = CreditAccount.INITIAL_SCORE + creditLogMapper.sumDeltaForUpdate(userId);
        CreditAccount patch = new CreditAccount();
        patch.setUserId(userId);
        patch.setScore(CreditAccount.clamp(raw));
        patch.setUpdatedAt(now);
        creditAccountMapper.updateById(patch);
    }

    /** 补建账户；并发下靠主键冲突兜住。 */
    private void ensureAccount(Long userId) {
        if (userId == null) {
            return;
        }
        CreditAccount account = new CreditAccount();
        account.setUserId(userId);
        account.setScore(CreditAccount.INITIAL_SCORE);
        account.setUpdatedAt(LocalDateTime.now(clock));
        try {
            creditAccountMapper.insert(account);
        } catch (DuplicateKeyException e) {
            log.debug("信用账户已存在，忽略补建：userId={}", userId);
        }
    }
}
