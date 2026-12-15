package com.xharness.service;

import org.junit.jupiter.api.Test;

import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 项目工作目录推导规则的单元测试。
 * 规则：{workspace-root}/{项目名}，项目名里的路径非法字符替换为下划线。
 */
class GitWorkspacePathTest {

    @Test
    void joinsWorkspaceRootAndProjectName() {
        assertEquals(Paths.get("D:/ws", "demo-app").toString(),
                GitWorkspaceService.workDirOf("D:/ws", "demo-app"));
    }

    @Test
    void replacesIllegalPathCharacters() {
        assertEquals(Paths.get("D:/ws", "a_b_c").toString(),
                GitWorkspaceService.workDirOf("D:/ws", "a/b:c"));
        assertEquals(Paths.get("D:/ws", "x_y").toString(),
                GitWorkspaceService.workDirOf("D:/ws", "x|y"));
    }

    @Test
    void fallsBackToProjectWhenNameIsBlank() {
        assertEquals(Paths.get("D:/ws", "project").toString(),
                GitWorkspaceService.workDirOf("D:/ws", "   "));
        assertEquals(Paths.get("D:/ws", "project").toString(),
                GitWorkspaceService.workDirOf("D:/ws", null));
    }
}
