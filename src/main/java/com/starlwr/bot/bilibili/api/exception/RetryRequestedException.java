package com.starlwr.bot.bilibili.api.exception;

/**
 * 主动重试请求
 */
public class RetryRequestedException extends RuntimeException {
    public RetryRequestedException(String message) {
        super(message);
    }
}
