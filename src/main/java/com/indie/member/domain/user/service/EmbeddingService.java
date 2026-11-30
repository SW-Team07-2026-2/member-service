package com.indie.member.domain.user.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.indie.member.domain.user.dto.response.EmbeddingResponse;
import com.indie.member.domain.user.dto.response.EmbeddingSaved;
import com.indie.member.domain.user.repository.UserEmbeddingRepository;
import com.indie.member.global.common.exception.CommonErrorCode;
import com.indie.member.global.common.exception.GeneralException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.regex.Pattern;

/**
 * 추천 서비스가 생성한 회원 벡터를 TEXT로 저장하고 조회합니다. 모델과 차원은 추천 서비스가 관리합니다.
 * '[숫자,숫자,...]' 형식과 유한한 float 값만 검증하며 숫자 개수는 제한하지 않습니다.
 * 추천 서비스의 취향 상태 JSON({"vector": [...], ...})도 받아 문자열 그대로 보관합니다 - 읽는 쪽이 JSON 으로 다시 풉니다.
 */
@Service
public class EmbeddingService {

    private static final Pattern NUMBER = Pattern.compile("[-+]?(\\d+\\.?\\d*|\\.\\d+)([eE][-+]?\\d+)?");
    static final int MAX_STATE_BYTES = 512 * 1024;   // 취향 상태 JSON 상한 - Gateway 수집 경로 본문 한도(1 MiB) 안

    private final UserEmbeddingRepository repository;
    private final Clock clock;

    public EmbeddingService(UserEmbeddingRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    /**
     * 회원 벡터 상세를 조회합니다.
     *
     * @param userId 조회하거나 처리할 회원 ID
     */
    @Transactional(readOnly = true)
    public EmbeddingResponse get(long userId) {
        return repository.findById(userId)
                .map(e -> new EmbeddingResponse(e.getId(), e.getEmbedding(), e.getEmbeddingUpdatedAt()))
                .orElseThrow(() -> new GeneralException(CommonErrorCode.NOT_FOUND));
    }

    /**
     * 회원 벡터 정보를 저장합니다.
     *
     * @param userId 조회하거나 처리할 회원 ID
     * @param embedding 저장할 회원 벡터
     */
    @Transactional
    public EmbeddingSaved save(long userId, String embedding) {
        String text = embedding.strip();
        return store(userId, text, dimension(text));
    }

    /**
     * 추천 서비스 취향 상태 JSON 을 문자열로 저장합니다. vector 숫자 개수를 차원으로 돌려줍니다.
     *
     * @param userId 조회하거나 처리할 회원 ID
     * @param state {"vector": [숫자,...], ...} 취향 상태 - vector 외 필드는 검사하지 않고 그대로 보관
     */
    @Transactional
    public EmbeddingSaved saveState(long userId, JsonNode state) {
        int dimension = stateDimension(state);
        String text = state.toString();
        if (text.getBytes(StandardCharsets.UTF_8).length > MAX_STATE_BYTES) {
            throw new GeneralException(CommonErrorCode.INVALID_REQUEST);
        }
        return store(userId, text, dimension);
    }

    private EmbeddingSaved store(long userId, String text, int dimension) {
        OffsetDateTime now = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);   // DB(timestamptz) 정밀도와 같게
        if (repository.update(userId, text, now) == 0) {
            throw new GeneralException(CommonErrorCode.NOT_FOUND);
        }
        return new EmbeddingSaved(userId, dimension, now);
    }

    /** 객체이고 vector 가 숫자 배열(비어 있어도 됨)인지 확인하고 숫자 개수를 돌려줍니다. NaN, Infinity, float 범위를 넘는 값은 받지 않습니다 */
    static int stateDimension(JsonNode state) {
        if (state == null || !state.isObject()) {
            throw new GeneralException(CommonErrorCode.INVALID_REQUEST);
        }
        JsonNode vector = state.get("vector");
        if (vector == null || !vector.isArray()) {
            throw new GeneralException(CommonErrorCode.INVALID_REQUEST);
        }
        for (JsonNode value : vector) {
            if (!value.isNumber() || !Float.isFinite(value.floatValue())) {
                throw new GeneralException(CommonErrorCode.INVALID_REQUEST);
            }
        }
        return vector.size();
    }

    /** '[숫자,숫자,...]' 인지 확인하고 숫자 개수를 돌려줍니다. NaN, Infinity, float 범위를 넘는 값은 받지 않습니다 */
    static int dimension(String text) {
        if (text.length() < 2 || text.charAt(0) != '[' || text.charAt(text.length() - 1) != ']') {
            throw new GeneralException(CommonErrorCode.INVALID_REQUEST);
        }
        String[] numbers = text.substring(1, text.length() - 1).split(",", -1);
        for (String raw : numbers) {
            String number = raw.strip();
            if (!NUMBER.matcher(number).matches() || !Float.isFinite(Float.parseFloat(number))) {
                throw new GeneralException(CommonErrorCode.INVALID_REQUEST);
            }
        }
        return numbers.length;
    }
}
