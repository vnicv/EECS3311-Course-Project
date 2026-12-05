package com.nicole.newsagent.ai;

import dev.langchain4j.model.chat.ChatLanguageModel;
import dev.langchain4j.model.ollama.OllamaChatModel;

public class LLMClient {
    private final ChatLanguageModel chatModel;
    private static final String DEFAULT_OLLAMA_URL = "http://localhost:11434";

    public LLMClient() {
        String baseUrl = System.getenv("OLLAMA_BASE_URL");
        if (baseUrl == null || baseUrl.isBlank()) {
            baseUrl = DEFAULT_OLLAMA_URL;
        }

        this.chatModel = OllamaChatModel.builder().baseUrl(baseUrl).modelName("llama3").temperature(0.5).build();
    }
    
    /*
    // Connect to Ollama running locally on port 11434
    public LLMClient() {
        // Note: temperature value ==> higher is more creative (1.0), lower is more coherant/factually accurate (0.1) 
        this.chatModel = OllamaChatModel.builder().baseUrl("http://localhost:11434").modelName("llama3").temperature(0.5).build();
    }
    */

    public String generate(String prompt) {
        return chatModel.generate(prompt);
    }

    public ChatLanguageModel getChatModel() {
        return chatModel;
    }
}
