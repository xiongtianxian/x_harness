package com.xharness.service;

import com.xharness.config.HarnessProperties;
import com.xharness.entity.Skill;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 技能注入筛选：避免把每个技能的完整说明都塞进提示词。
 * <p>
 * 策略（harness.skills.inject-mode）：
 * <ul>
 *   <li>smart（默认）：按任务语义给技能打分，只把最相关的 topK 个技能的简述注入提示词，
 *       其余技能只列名字；SKILL.md 已由 SkillService 落到 ~/.orca/skills，Agent 需要时再读全文。</li>
 *   <li>index：全部只列名字，不注入任何说明。</li>
 *   <li>all：旧行为，全部技能带说明注入（回滚用）。</li>
 * </ul>
 * 打分是纯本地词面匹配，不调用模型，毫秒级。
 */
@Component
public class SkillSelector {

    private static final Pattern EN_TOKEN = Pattern.compile("[a-zA-Z][a-zA-Z0-9_+#.\\-]{1,}");
    private static final Pattern ZH_SEGMENT = Pattern.compile("[\\u4e00-\\u9fa5]{3,}");

    private static final Set<String> EN_STOP = Set.of(
            "the", "and", "for", "with", "to", "of", "in", "on", "is", "are", "use", "using", "this", "that",
            "or", "by", "as", "be", "it", "from", "your", "you", "can", "will", "all", "any", "not", "when",
            "then", "than", "into", "out", "each", "every", "has", "have", "been", "was", "were", "its",
            "their", "also", "more", "most", "some", "such", "code", "file", "files", "task", "tasks");

    private static final Set<String> ZH_STOP = Set.of(
            "功能", "实现", "需要", "使用", "进行", "任务", "项目", "代码", "文件", "文档", "可以", "如果", "以及",
            "或者", "通过", "根据", "相关", "内容", "说明", "步骤", "要求", "结果", "问题", "方式", "一个", "这个",
            "我们", "他们", "支持", "包括", "例如", "比如", "以下", "以上", "当前", "全部", "所有", "不会", "不能",
            "不要", "然后", "最后", "首先", "其次", "给出", "输出", "输入", "保证", "避免", "必须", "每个", "每种",
            "开始", "完成", "之后", "之前", "时候", "情况", "部分", "基础", "提供", "作为", "已经", "其中", "但是",
            "因为", "所以", "并且", "而且", "不是", "就是", "还是", "只是", "一次", "同时", "具体", "主要");

    /** 筛选结果：相关技能给简述，其余只列名字 */
    public static class Split {        public final List<Skill> focused;
        public final List<Skill> others;

        public Split(List<Skill> focused, List<Skill> others) {
            this.focused = focused;
            this.others = others;
        }
    }

    public Split split(String prompt, List<Skill> skills, HarnessProperties.Skills cfg) {
        if (skills == null || skills.isEmpty()) return new Split(List.of(), List.of());
        String mode = cfg == null ? "smart" : String.valueOf(cfg.getInjectMode());
        if ("all".equalsIgnoreCase(mode)) return new Split(new ArrayList<>(skills), List.of());
        if ("index".equalsIgnoreCase(mode)) return new Split(List.of(), new ArrayList<>(skills));
        int topK = cfg == null || cfg.getTopK() <= 0 ? 3 : cfg.getTopK();

        String text = prompt == null ? "" : prompt;
        String lower = text.toLowerCase(Locale.ROOT);
        Set<String> promptEn = enTokens(text);

        List<Skill> matched = new ArrayList<>();
        List<Integer> scores = new ArrayList<>();
        for (Skill s : skills) {
            int score = score(text, lower, promptEn, s);
            if (score > 0) {
                matched.add(s);
                scores.add(score);
            }
        }
        // 按分数降序（简单插入排序，技能数量级很小）
        for (int i = 1; i < matched.size(); i++) {
            Skill si = matched.get(i);
            int vi = scores.get(i);
            int j = i - 1;
            while (j >= 0 && scores.get(j) < vi) {
                matched.set(j + 1, matched.get(j));
                scores.set(j + 1, scores.get(j));
                j--;
            }
            matched.set(j + 1, si);
            scores.set(j + 1, vi);
        }

        List<Skill> focused = new ArrayList<>();
        for (int i = 0; i < matched.size() && focused.size() < topK; i++) focused.add(matched.get(i));
        Set<Long> focusedIds = new HashSet<>();
        focused.forEach(s -> focusedIds.add(s.getId()));
        List<Skill> others = new ArrayList<>();
        for (Skill s : skills) if (!focusedIds.contains(s.getId())) others.add(s);
        return new Split(focused, others);
    }

    private int score(String prompt, String promptLower, Set<String> promptEn, Skill s) {
        int score = 0;
        // 技能名称 / 英文标识 / key 直接出现在任务描述里，强命中
        for (String key : nameKeys(s)) {
            if (key.length() >= 2 && promptLower.contains(key.toLowerCase(Locale.ROOT))) score += 10;
        }
        // 类别（需求/研发/审查/测试）命中
        if (StringUtils.hasText(s.getCategory()) && prompt.contains(s.getCategory())) score += 3;
        // 英文技术名词交集
        Set<String> skillEn = enTokens((s.getDescription() == null ? "" : s.getDescription())
                + " " + (s.getUsageHint() == null ? "" : s.getUsageHint()));
        int enHits = 0;
        for (String w : skillEn) {
            if (promptEn.contains(w) && ++enHits >= 10) break;
        }
        score += enHits * 2;
        // 中文片段交集（3~6 字滑动窗口）
        Set<String> frags = zhFragments((s.getDescription() == null ? "" : s.getDescription())
                + " " + (s.getUsageHint() == null ? "" : s.getUsageHint()));
        int zhHits = 0;
        for (String f : frags) {
            if (prompt.contains(f) && ++zhHits >= 20) break;
        }
        return score + zhHits;
    }

    private Set<String> nameKeys(Skill s) {
        Set<String> keys = new LinkedHashSet<>();
        for (String v : new String[]{s.getName(), s.getNameEn(), s.getKeyName()}) {
            if (!StringUtils.hasText(v)) continue;
            String t = v.trim();
            keys.add(t);
            for (String part : t.toLowerCase(Locale.ROOT).split("[-_\\s]+")) {
                if (part.length() >= 3) keys.add(part);
            }
        }
        return keys;
    }

    private Set<String> enTokens(String text) {
        Set<String> out = new HashSet<>();
        if (!StringUtils.hasText(text)) return out;
        Matcher m = EN_TOKEN.matcher(text);
        while (m.find()) {
            String w = m.group().toLowerCase(Locale.ROOT);
            if (w.length() >= 3 && !EN_STOP.contains(w)) out.add(w);
        }
        return out;
    }

    private Set<String> zhFragments(String text) {
        Set<String> out = new HashSet<>();
        if (!StringUtils.hasText(text)) return out;
        Matcher m = ZH_SEGMENT.matcher(text);
        while (m.find()) {
            String seg = m.group();
            // 2 字词（页面/组件/样式/测试/审查…）信息量最大，必须保留；3~6 字提高精确度
            for (int len = 2; len <= 6; len++) {
                for (int i = 0; i + len <= seg.length(); i++) {
                    String frag = seg.substring(i, i + len);
                    if (ZH_STOP.contains(frag)) continue;
                    out.add(frag);
                    if (out.size() >= 400) return out;
                }
            }
        }
        return out;
    }
}
