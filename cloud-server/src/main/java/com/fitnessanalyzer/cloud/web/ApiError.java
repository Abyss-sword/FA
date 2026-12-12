package com.fitnessanalyzer.cloud.web;

/** Stable API error body: {@code {code,message,requestId}}. */
public record ApiError(String code, String message, String requestId) {
}
