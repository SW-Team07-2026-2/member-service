package com.indie.member.domain.metric.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.indie.member.domain.metric.dto.request.MetricEvent;
import com.indie.member.domain.metric.dto.response.MetricAggregate;
import com.indie.member.domain.metric.dto.response.MetricBulkRow;
import com.indie.member.domain.metric.dto.response.MetricRow;
import com.indie.member.domain.metric.entity.MetricTargetType;
import com.indie.member.domain.metric.entity.MetricType;
import com.indie.member.domain.metric.repository.MetricCursor;
import com.indie.member.domain.metric.repository.MetricRepository;
import com.indie.member.domain.metric.repository.MetricRepository.Filter;
import com.indie.member.domain.metric.repository.MetricRepository.NewMetric;
import com.indie.member.domain.user.repository.UserRepository;
import com.indie.member.global.common.exception.CommonErrorCode;
import com.indie.member.global.common.exception.GeneralException;
import com.indie.member.global.common.response.CursorPage;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 회원 행동을 6개월간 보관하고 회원별 원본 또는 집계 결과를 제공합니다. AI는 이 API를 통해 조회합니다. */
@Service
public class MetricService {

    /** 클라이언트 시계는 믿을 수 없습니다 - 받은 시각 기준 이 범위를 벗어난 행동은 그 건만 버립니다 */
    private static final Duration MAX_PAST = Duration.ofHours(24);
    private static final Duration MAX_FUTURE = Duration.ofMinutes(5);
    private static final int MAX_PROPERTIES_LENGTH = 2000;

    public static final int RETENTION_MONTHS = 6;
    private static final int DEFAULT_RANGE_DAYS = 30;

    private final MetricRepository metricRepository;
    private final UserRepository userRepository;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public MetricService(MetricRepository metricRepository, UserRepository userRepository, ObjectMapper objectMapper,
                         Clock clock) {
        this.metricRepository = metricRepository;
        this.userRepository = userRepository;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    /**
     * 수집 - 저장된 수를 돌려줍니다. 이미 저장된 metricId 와 시각 범위를 벗어난 행동은 수에서 빠집니다.
     * 형식 오류는 요청 전체를 400 으로 거절하지만 (컨트롤러 검증), 시각만 벗어난 행동은 그 건만 버립니다 -
     * 시계가 틀어진 클라이언트가 묶음 전체를 잃지 않게. 서버만 기록하는 종류(MetricType.server)도 그 건만 버립니다.
     *
     * @param userId 조회하거나 처리할 회원 ID
     * @param events 수집할 행동 묶음
     */
    @Transactional
    public int collect(long userId, List<MetricEvent> events) {
        requireUser(userId);
        OffsetDateTime now = OffsetDateTime.now(clock);
        OffsetDateTime oldest = now.minus(MAX_PAST);
        OffsetDateTime latest = now.plus(MAX_FUTURE);
        List<NewMetric> accepted = new ArrayList<>();
        for (MetricEvent e : events) {
            if (e.metricType().server() || e.occurredAt().isBefore(oldest) || e.occurredAt().isAfter(latest)) {
                continue;
            }
            accepted.add(new NewMetric(e.metricId(), e.sessionId(), e.pageViewId(), e.targetType(), e.targetId(),
                    e.metricType(), e.metricValue(), json(e.properties()), e.occurredAt()));
        }
        return metricRepository.insertIgnore(userId, accepted);
    }

    /**
     * 서버 기록 (ServerMetricConsumer) - metricId 는 이벤트에서 정한 값이라 다시 받아도 한 번만 저장됩니다.
     * 탈퇴한 회원(행 없음)이면 0 - 새 소비자 그룹은 지난 이벤트부터 읽어서 탈퇴 회원의 이벤트가 섞여 옵니다.
     * 보관 기간(6개월)보다 오래된 행동도 버립니다 (넣어도 MetricRetentionJob 이 지웁니다).
     *
     * @param userId 조회하거나 처리할 회원 ID
     * @param metrics 저장할 서버 행동 목록
     */
    @Transactional
    public int record(long userId, List<NewMetric> metrics) {
        if (!userRepository.existsById(userId)) {
            return 0;
        }
        OffsetDateTime oldest = OffsetDateTime.now(clock).minusMonths(RETENTION_MONTHS);
        return metricRepository.insertIgnore(userId, metrics.stream().filter(m -> m.occurredAt().isAfter(oldest)).toList());
    }

    /**
     * AI 용 - (대상, 행동 종류)별 합계
     *
     * @param userId 조회하거나 처리할 회원 ID
     * @param from 조회 시작 시각
     * @param to 조회 종료 시각
     * @param targetTypes 조회할 행동 대상 종류
     * @param metricTypes 조회할 행동 종류
     * @param limit 최대 조회 개수
     */
    @Transactional(readOnly = true)
    public List<MetricAggregate> aggregate(long userId, OffsetDateTime from, OffsetDateTime to,
                                           List<MetricTargetType> targetTypes, List<MetricType> metricTypes, int limit) {
        requireUser(userId);
        return metricRepository.aggregate(userId, filter(from, to, targetTypes, metricTypes), limit);
    }

    /**
     * AI 용 - 원본 행 (커서 페이지)
     *
     * @param userId 조회하거나 처리할 회원 ID
     * @param from 조회 시작 시각
     * @param to 조회 종료 시각
     * @param targetTypes 조회할 행동 대상 종류
     * @param metricTypes 조회할 행동 종류
     * @param cursor 다음 조회 시작점을 나타내는 커서
     * @param limit 최대 조회 개수
     */
    @Transactional(readOnly = true)
    public CursorPage<MetricRow> rows(long userId, OffsetDateTime from, OffsetDateTime to,
                                      List<MetricTargetType> targetTypes, List<MetricType> metricTypes,
                                      MetricCursor cursor, int limit) {
        requireUser(userId);
        List<MetricRow> fetched = metricRepository.findRows(userId, filter(from, to, targetTypes, metricTypes), cursor, limit + 1);
        boolean hasNext = fetched.size() > limit;
        List<MetricRow> items = hasNext ? fetched.subList(0, limit) : fetched;
        MetricRow last = items.isEmpty() ? null : items.get(items.size() - 1);
        return new CursorPage<>(items, hasNext ? new MetricCursor(last.occurredAt(), last.metricId()).encode() : null, hasNext);
    }

    /**
     * AI 배치 학습용 - 전체 회원 원본 행 (오름차순 커서 페이지). 탈퇴 회원 행은 회원 삭제와 함께 지워져 없습니다
     *
     * @param from 조회 시작 시각
     * @param to 조회 종료 시각
     * @param targetTypes 조회할 행동 대상 종류
     * @param metricTypes 조회할 행동 종류
     * @param cursor 다음 조회 시작점을 나타내는 커서
     * @param limit 최대 조회 개수
     */
    @Transactional(readOnly = true)
    public CursorPage<MetricBulkRow> allRows(OffsetDateTime from, OffsetDateTime to,
                                             List<MetricTargetType> targetTypes, List<MetricType> metricTypes,
                                             MetricCursor cursor, int limit) {
        List<MetricBulkRow> fetched = metricRepository.findAllRows(filter(from, to, targetTypes, metricTypes), cursor, limit + 1);
        boolean hasNext = fetched.size() > limit;
        List<MetricBulkRow> items = hasNext ? fetched.subList(0, limit) : fetched;
        MetricBulkRow last = items.isEmpty() ? null : items.get(items.size() - 1);
        return new CursorPage<>(items, hasNext ? new MetricCursor(last.occurredAt(), last.metricId()).encode() : null, hasNext);
    }

    /** 기간 - to 가 없으면 지금, from 이 없으면 to 의 30일 전. 보관 기간(6개월)보다 긴 범위는 400 */
    private Filter filter(OffsetDateTime from, OffsetDateTime to, List<MetricTargetType> targetTypes, List<MetricType> metricTypes) {
        OffsetDateTime end = to == null ? OffsetDateTime.now(clock) : to;
        OffsetDateTime start = from == null ? end.minusDays(DEFAULT_RANGE_DAYS) : from;
        if (!start.isBefore(end) || start.isBefore(end.minusMonths(RETENTION_MONTHS))) {
            throw new GeneralException(CommonErrorCode.INVALID_REQUEST);
        }
        return new Filter(start, end, targetTypes == null ? List.of() : targetTypes, metricTypes == null ? List.of() : metricTypes);
    }

    private void requireUser(long userId) {
        if (!userRepository.existsById(userId)) {
            throw new GeneralException(CommonErrorCode.NOT_FOUND);
        }
    }

    private String json(Map<String, Object> properties) {
        if (properties == null || properties.isEmpty()) {
            return "{}";
        }
        try {
            String json = objectMapper.writeValueAsString(properties);
            if (json.length() > MAX_PROPERTIES_LENGTH) {
                throw new GeneralException(CommonErrorCode.INVALID_REQUEST);
            }
            return json;
        } catch (JsonProcessingException e) {
            throw new GeneralException(CommonErrorCode.INVALID_REQUEST);
        }
    }
}
