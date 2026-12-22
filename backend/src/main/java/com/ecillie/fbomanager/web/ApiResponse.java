package com.ecillie.fbomanager.web;

public record ApiResponse<T>(T data, ApiMeta meta) {
}
