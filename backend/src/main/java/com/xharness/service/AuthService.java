package com.xharness.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.xharness.common.BizException;
import com.xharness.dto.LoginRequest;
import com.xharness.dto.LoginResponse;
import com.xharness.entity.Person;
import com.xharness.mapper.PersonMapper;
import com.xharness.config.HarnessProperties;
import com.xharness.security.JwtUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class AuthService {

    private final PersonMapper personMapper;
    private final PasswordEncoder passwordEncoder;
    private final JwtUtil jwtUtil;
    private final HarnessProperties props;

    public LoginResponse login(LoginRequest req) {
        Person p = personMapper.selectOne(new LambdaQueryWrapper<Person>()
                .eq(Person::getUsername, req.getUsername())
                .eq(Person::getStatus, 1)
                .last("limit 1"));
        if (p == null || p.getPasswordHash() == null
                || !passwordEncoder.matches(req.getPassword(), p.getPasswordHash())) {
            throw new BizException(401, "用户名或密码错误");
        }
        if (!"REAL".equals(p.getKind())) {
            throw new BizException(403, "虚拟员工不能登录");
        }
        LoginResponse resp = new LoginResponse();
        resp.setToken(jwtUtil.generate(p.getId(), p.getUsername(), p.getKind()));
        resp.setPersonId(p.getId());
        resp.setUsername(p.getUsername());
        resp.setName(p.getName());
        resp.setKind(p.getKind());
        resp.setAdmin(props.getAdminUsernames().contains(p.getUsername()));
        resp.setLeader(p.getLeader() != null && p.getLeader() == 1);
        return resp;
    }

    public Person current(Long personId) {
        Person p = personMapper.selectById(personId);
        if (p == null) {
            throw new BizException(401, "登录用户不存在");
        }
        return p;
    }
}
