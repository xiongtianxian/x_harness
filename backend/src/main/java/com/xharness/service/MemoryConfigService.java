package com.xharness.service;

import com.xharness.config.HarnessProperties;
import com.xharness.entity.MemoryConfig;
import com.xharness.mapper.MemoryConfigMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 记忆运行配置：TTL / 召回条数 / 自动审核，持久化在 memory_config 单行表 */
@Service
@RequiredArgsConstructor
public class MemoryConfigService {

    private final MemoryConfigMapper configMapper;
    private final HarnessProperties props;

    public MemoryConfig get() {
        MemoryConfig c = configMapper.selectById(1);
        if (c == null) {
            c = new MemoryConfig();
            c.setId(1);
            c.setTaskMemoryTtlDays(props.getTaskMemoryTtlDays());
            c.setRecallTopK(5);
            // 默认开启自动审核：任务完成后的结论自动进项目记忆，避免记忆池长期为空
            c.setAutoApprove(1);
            configMapper.insert(c);
        }
        return c;
    }

    public void update(Integer ttlDays, Integer topK, Boolean autoApprove) {
        MemoryConfig c = get();
        if (ttlDays != null) c.setTaskMemoryTtlDays(Math.max(1, ttlDays));
        if (topK != null) c.setRecallTopK(Math.max(1, Math.min(topK, 20)));
        if (autoApprove != null) c.setAutoApprove(autoApprove ? 1 : 0);
        configMapper.updateById(c);
    }

    public int ttlDays() {
        Integer v = get().getTaskMemoryTtlDays();
        return v == null ? props.getTaskMemoryTtlDays() : v;
    }

    public int topK() {
        Integer v = get().getRecallTopK();
        return v == null ? 5 : v;
    }

    public boolean autoApprove() {
        Integer v = get().getAutoApprove();
        return v != null && v == 1;
    }
}
