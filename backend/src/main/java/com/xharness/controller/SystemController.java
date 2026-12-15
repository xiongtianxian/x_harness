package com.xharness.controller;

import com.xharness.common.Result;
import com.xharness.config.HarnessProperties;
import com.xharness.security.AccessService;
import com.xharness.service.ModelService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/** 运行环境信息：前端展示当前执行引擎 / 默认模型，便于确认是否已切到 Orca */
@RestController
@RequestMapping("/system")
@RequiredArgsConstructor
public class SystemController {

    private final HarnessProperties props;
    private final ModelService modelService;
    private final AccessService access;

    @GetMapping("/info")
    public Result<Map<String, Object>> info() {
        Map<String, Object> m = new LinkedHashMap<>();
        String mode = props.getExecutor().getMode();
        m.put("executorMode", mode);
        m.put("executorLabel", switch (mode == null ? "" : mode.toLowerCase()) {
            case "orca" -> "Orca 执行";
            case "cli" -> "本机 Agent CLI";
            case "http" -> "远端执行服务";
            default -> "桩执行器（离线）";
        });
        m.put("orcaBin", props.getExecutor().getOrcaBin());
        m.put("orcaAgent", props.getExecutor().getOrcaAgent());
        m.put("workspaceRoot", props.getWorkspaceRoot());
        m.put("timeoutSec", props.getExecutor().getTimeoutSec());
        Long personId = access.currentPersonId();
        m.put("defaultModel", modelService.defaultModelName(personId));
        m.put("keyedModels", modelService.keyedModelCount(personId));
        return Result.ok(m);
    }
}
