package com.nicole.newsagent.ai;

import dev.langchain4j.model.chat.ChatLanguageModel;
import dev.langchain4j.model.ollama.OllamaChatModel;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

public class LLMClient {
    private final ChatLanguageModel chatModel;
    private static final String DEFAULT_OLLAMA_URL = "http://localhost:11434";

    public LLMClient() {
        this(0.5);
    }

    public LLMClient(double temperature) {
        String baseUrl = System.getenv("OLLAMA_BASE_URL");
        if (baseUrl == null || baseUrl.isBlank()) {
            baseUrl = DEFAULT_OLLAMA_URL;
        }

        this.chatModel = OllamaChatModel.builder()
                .baseUrl(baseUrl)
                .modelName("llama3")
                .temperature(temperature)
                .build();
    }
    /* 
    public LLMClient() {
        String baseUrl = System.getenv("OLLAMA_BASE_URL");
        if (baseUrl == null || baseUrl.isBlank()) {
            baseUrl = DEFAULT_OLLAMA_URL;
        }

        this.chatModel = OllamaChatModel.builder().baseUrl(baseUrl).modelName("llama3").temperature(0.5).build();
    }
    */
    

    public String generate(String prompt) {
        return chatModel.generate(prompt);
    }

    public String generateJson(String prompt) {
        String baseUrl = System.getenv("OLLAMA_BASE_URL");
        if (baseUrl == null || baseUrl.isBlank()) {
            baseUrl = DEFAULT_OLLAMA_URL;
        }
        baseUrl = baseUrl.replaceAll("/+$", "");

        JSONObject requestBody = new JSONObject()
                .put("model", "llama3")
                .put("stream", false)
                .put("format", "json")
                .put("options", new JSONObject().put("temperature", 0.0))
                .put("messages", new JSONArray().put(
                        new JSONObject()
                                .put("role", "user")
                                .put("content", prompt)
                ));

        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/chat"))
                .timeout(Duration.ofSeconds(100))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(requestBody.toString()))
                .build();

        try {
            HttpResponse<String> response = client.send(
                    request,
                    HttpResponse.BodyHandlers.ofString()
            );

            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IllegalStateException(
                        "Ollama returned HTTP " + response.statusCode()
                );
            }

            String content = new JSONObject(response.body())
                    .getJSONObject("message")
                    .getString("content");

            // Keep a local check before returning the response.
            new JSONObject(content);
            return content;

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Ollama JSON request was interrupted.", e);
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("Ollama JSON request failed.", e);
        }
    }

    public ChatLanguageModel getChatModel() {
        return chatModel;
    }
}
