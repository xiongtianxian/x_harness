package com.xharness.service;

import com.xharness.dto.UsageModelRow;
import com.xharness.dto.UsagePersonRow;
import com.xharness.dto.UsageReport;
import com.xharness.mapper.UsageMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 用量统计：把「人 × 模型」的扁平行聚成「人 → 模型列表」两层结构。
 * <p>
 * 口径说明：
 * 1) 只统计 status=DONE 且采集到用量的阶段，历史数据（未采集）单独计数提示，不混进 0；
 * 2) 归属按会话主人（agent_session.person_id），不看 API Key 属于谁；
 * 3) 一次多智能体协作会产生多条阶段记录，费用按阶段累加，不重复计算任务级时长。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UsageService {

    private final UsageMapper usageMapper;

    /** 某人的用量（含按模型拆解） */
    public UsageReport mine(Long personId, LocalDateTime from, LocalDateTime to) {
        return build("me", personId, from, to);
    }

    /** 全平台用量（仅管理员） */
    public UsageReport all(LocalDateTime from, LocalDateTime to) {
        return build("all", null, from, to);
    }

    private UsageReport build(String scope, Long personId, LocalDateTime from, LocalDateTime to) {
        List<UsageModelRow> flat = usageMapper.aggregate(personId, from, to);

        Map<Long, UsagePersonRow> byPerson = new LinkedHashMap<>();
        for (UsageModelRow m : flat) {
            UsagePersonRow person = byPerson.computeIfAbsent(m.getPersonId(), id -> {
                UsagePersonRow p = new UsagePersonRow();
                p.setPersonId(id);
                p.setPersonName(m.getPersonName());
                p.setCalls(0L);
                p.setInputTokens(0L);
                p.setOutputTokens(0L);
                p.setCostUsd(BigDecimal.ZERO);
                return p;
            });
            person.getModels().add(m);
            person.setCalls(person.getCalls() + nz(m.getCalls()));
            person.setInputTokens(person.getInputTokens() + nz(m.getInputTokens()));
            person.setOutputTokens(person.getOutputTokens() + nz(m.getOutputTokens()));
            if (m.getCostUsd() != null) person.setCostUsd(person.getCostUsd().add(m.getCostUsd()));
        }

        UsageReport report = new UsageReport();
        report.setScope(scope);
        report.setFrom(from);
        report.setTo(to);
        report.getRows().addAll(byPerson.values());

        UsageReport.Summary sum = report.getSummary();
        sum.setCalls(0L);
        sum.setInputTokens(0L);
        sum.setOutputTokens(0L);
        sum.setCostUsd(BigDecimal.ZERO);
        sum.setPersons(byPerson.size());
        sum.setModels((int) flat.stream().map(UsageModelRow::getModelKey).distinct().count());
        for (UsagePersonRow p : byPerson.values()) {
            sum.setCalls(sum.getCalls() + nz(p.getCalls()));
            sum.setInputTokens(sum.getInputTokens() + nz(p.getInputTokens()));
            sum.setOutputTokens(sum.getOutputTokens() + nz(p.getOutputTokens()));
            sum.setCostUsd(sum.getCostUsd().add(p.getCostUsd()));
        }
        sum.setTotalTokens(sum.getInputTokens() + sum.getOutputTokens());

        Long uncollected = usageMapper.countUncollected(personId, from, to);
        report.setUncollected(uncollected == null ? 0L : uncollected);
        return report;
    }

    private long nz(Long v) {
        return v == null ? 0L : v;
    }
}
