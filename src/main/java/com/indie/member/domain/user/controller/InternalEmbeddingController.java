package com.indie.member.domain.user.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.indie.member.domain.user.dto.response.EmbeddingResponse;
import com.indie.member.domain.user.dto.response.EmbeddingSaved;
import com.indie.member.domain.user.service.EmbeddingService;
import com.indie.member.global.common.response.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** AI -> Gateway 서명 경로 -> Member 회원 벡터 조회와 저장. 내부 토큰으로 인증합니다. */
@RestController
@RequestMapping("/internal/members/{userId}/embedding")
public class InternalEmbeddingController {

    private final EmbeddingService embeddingService;

    public InternalEmbeddingController(EmbeddingService embeddingService) {
        this.embeddingService = embeddingService;
    }

    /**
     * 회원 벡터를 조회합니다.
     *
     * @param userId 조회하거나 처리할 회원 ID
     */
    @GetMapping
    public ApiResponse<EmbeddingResponse> get(@PathVariable long userId) {
        return ApiResponse.onSuccess(embeddingService.get(userId));
    }

    /**
     * 회원 벡터를 저장합니다.
     *
     * @param userId 조회하거나 처리할 회원 ID
     * @param body {"embedding": "[숫자,...]"} 벡터 텍스트, 또는 추천 서비스 취향 상태 JSON {"vector": [숫자,...], ...}
     */
    @PutMapping
    public ApiResponse<EmbeddingSaved> save(@PathVariable long userId, @RequestBody JsonNode body) {
        JsonNode embedding = body.path("embedding");
        return ApiResponse.onSuccess(embedding.isTextual()
                ? embeddingService.save(userId, embedding.asText())
                : embeddingService.saveState(userId, body));
    }
}
