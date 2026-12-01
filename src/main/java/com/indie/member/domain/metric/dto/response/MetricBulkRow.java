package com.indie.member.domain.metric.dto.response;

import com.fasterxml.jackson.annotation.JsonRawValue;
import com.indie.member.domain.metric.entity.MetricTargetType;
import com.indie.member.domain.metric.entity.MetricType;

import java.time.OffsetDateTime;
import java.util.UUID;

/** 전체 회원 원본 행동 1건 (AI 배치 학습용) - MetricRow 에 userId 를 더한 모양. targetId 는 SEARCH 만 null */
public record MetricBulkRow(long userId, UUID metricId, MetricTargetType targetType, Long targetId, MetricType metricType,
                            long metricValue, @JsonRawValue String properties, OffsetDateTime occurredAt) {}
