package com.xharness.mcp;

import lombok.Data;

import java.util.Map;

/** MCP JSON-RPC 2.0 消息 */
@Data
public class McpJsonRpc {
    private String jsonrpc = "2.0";
    private Object id;
    private String method;
    private Map<String, Object> params;

    @Data
    public static class Response {
        private String jsonrpc = "2.0";
        private Object id;
        private Result result;
        private Error error;

        @Data
        public static class Result {
            private Object content;
            private Boolean isError;
        }

        @Data
        public static class Error {
            private int code;
            private String message;
        }
    }
}
