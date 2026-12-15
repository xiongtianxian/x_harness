package com.xharness.dto;

import lombok.Data;

@Data
public class DbConfigRequest {
    private String dbUrl;
    private String dbName;
    private String dbUser;
    /** 数据库密码明文，写入密钥库，ref 由平台生成 */
    private String dbPassword;
    private Integer dbMcpEnabled;
}
