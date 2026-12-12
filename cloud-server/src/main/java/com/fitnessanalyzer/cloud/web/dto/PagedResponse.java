package com.fitnessanalyzer.cloud.web.dto;

import java.util.List;

/** Simple offset pagination envelope. */
public record PagedResponse<T>(List<T> items, long total, int limit, int offset) {
}
