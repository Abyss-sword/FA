package com.fitnessanalyzer.cloud.service;

import com.fitnessanalyzer.cloud.domain.Workspace;

/** Result of an idempotent workspace registration. */
public record RegisterResult(Workspace workspace, boolean created) {
}
