package com.henry.rag.rag;

import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class DocumentRerankerTest {

    private static final String URL = "https://mock-rerank/api/v1/services/rerank/text-rerank/text-rerank";

    private static Document doc(String id, String text) {
        return new Document(id, text, Map.of("fileName", id + ".txt"));
    }

    private static DocumentReranker reranker(RestClient.Builder builder, boolean enabled,
                                              int topN, double minScore) {
        return new DocumentReranker(builder.build(), enabled, "gte-rerank-v2", topN, minScore, "test-key");
    }

    private static RestClient.Builder mockBuilder() {
        return RestClient.builder().baseUrl("https://mock-rerank");
    }

    @Test
    void reranksAndKeepsTopNByScore() {
        RestClient.Builder builder = mockBuilder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(URL))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("""
                        {"output":{"results":[
                          {"index":0,"relevance_score":0.41},
                          {"index":1,"relevance_score":0.01},
                          {"index":2,"relevance_score":0.82}
                        ]}}
                        """, MediaType.APPLICATION_JSON));
        DocumentReranker reranker = reranker(builder, true, 2, 0.05);

        List<Document> result = reranker.rerank("迟到怎么罚款",
                List.of(doc("d1", "考勤制度"), doc("d2", "分班表"), doc("d3", "迟到罚款规则")));

        server.verify();
        assertEquals(List.of("d3", "d1"), result.stream().map(Document::getId).toList());
        // 返回给下游的仍是原始分片（保留 metadata 与向量分数），并带上精排分数供后置过滤使用
        assertEquals("d3.txt", result.get(0).getMetadata().get("fileName"));
        assertEquals(0.82, (Double) result.get(0).getMetadata().get(DocumentReranker.METADATA_RERANK_SCORE));
        assertEquals(0.41, (Double) result.get(1).getMetadata().get(DocumentReranker.METADATA_RERANK_SCORE));
    }

    @Test
    void ignoresCandidatesBeyondMaxCandidateLimit() {
        RestClient.Builder builder = mockBuilder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(URL)).andRespond(withSuccess("""
                {"output":{"results":[
                  {"index":0,"relevance_score":0.5},
                  {"index":30,"relevance_score":0.99}
                ]}}
                """, MediaType.APPLICATION_JSON));
        DocumentReranker reranker = reranker(builder, true, 5, 0.05);
        List<Document> docs = new java.util.ArrayList<>();
        for (int i = 0; i < 35; i++) {
            docs.add(doc("d" + i, "分片" + i));
        }

        List<Document> result = reranker.rerank("问题", docs);

        server.verify();
        // 只送前 30 条精排，index=30 属于未送出的候选，应被忽略
        assertEquals(List.of("d0"), result.stream().map(Document::getId).toList());
    }

    @Test
    void dropsDocsBelowMinScore() {
        RestClient.Builder builder = mockBuilder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(URL)).andRespond(withSuccess("""
                {"output":{"results":[
                  {"index":0,"relevance_score":0.6},
                  {"index":1,"relevance_score":0.01}
                ]}}
                """, MediaType.APPLICATION_JSON));
        DocumentReranker reranker = reranker(builder, true, 5, 0.05);

        List<Document> result = reranker.rerank("考勤", List.of(doc("d1", "考勤制度"), doc("d2", "分班表")));

        server.verify();
        assertEquals(List.of("d1"), result.stream().map(Document::getId).toList());
    }

    @Test
    void returnsEmptyWhenAllBelowMinScore() {
        RestClient.Builder builder = mockBuilder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(URL)).andRespond(withSuccess("""
                {"output":{"results":[{"index":0,"relevance_score":0.001}]}}
                """, MediaType.APPLICATION_JSON));
        DocumentReranker reranker = reranker(builder, true, 5, 0.05);

        assertTrue(reranker.rerank("完全无关的问题", List.of(doc("d1", "无关内容"))).isEmpty());
        server.verify();
    }

    @Test
    void fallsBackToOriginalOrderWhenRequestFails() {
        RestClient.Builder builder = mockBuilder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(URL)).andRespond(withServerError());
        DocumentReranker reranker = reranker(builder, true, 5, 0.05);

        List<Document> result = reranker.rerank("问题", List.of(doc("d1", "a"), doc("d2", "b")));

        server.verify();
        assertEquals(List.of("d1", "d2"), result.stream().map(Document::getId).toList());
    }

    @Test
    void bypassesWhenDisabled() {
        RestClient.Builder builder = mockBuilder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        DocumentReranker disabled = reranker(builder, false, 5, 0.05);

        List<Document> result = disabled.rerank("问题", List.of(doc("d1", "a"), doc("d2", "b")));

        assertEquals(List.of("d1", "d2"), result.stream().map(Document::getId).toList());
        server.verify();
    }
}
