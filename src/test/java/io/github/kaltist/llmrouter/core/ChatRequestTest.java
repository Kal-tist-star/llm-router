package io.github.kaltist.llmrouter.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ChatRequestTest {

    @Test
    void rejectsEmptyMessages() {
        assertThrows(IllegalArgumentException.class,
                () -> new ChatRequest(null, List.of(), 0.5, 10, "t"));
    }

    @Test
    void rejectsTemperatureOutOfRange() {
        assertThrows(IllegalArgumentException.class,
                () -> new ChatRequest(null, List.of(ChatMessage.user("hi")), 2.5, 10, "t"));
        assertThrows(IllegalArgumentException.class,
                () -> new ChatRequest(null, List.of(ChatMessage.user("hi")), -0.1, 10, "t"));
    }

    @Test
    void rejectsNonPositiveMaxTokens() {
        assertThrows(IllegalArgumentException.class,
                () -> new ChatRequest(null, List.of(ChatMessage.user("hi")), 0.5, 0, "t"));
    }

    @Test
    void blankTenantFallsBackToDefault() {
        ChatRequest request = new ChatRequest(null, List.of(ChatMessage.user("hi")), 1.0, 10, "   ");
        assertEquals(ChatRequest.DEFAULT_TENANT, request.tenant());
    }

    @Test
    void copiesMessagesDefensively() {
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(ChatMessage.user("hi"));
        ChatRequest request = new ChatRequest(null, messages, 0.5, 10, "t");
        messages.add(ChatMessage.user("added later"));
        assertEquals(1, request.messages().size());
    }

    @Test
    void simpleUsesDefaultTenantAndNullModel() {
        ChatRequest request = ChatRequest.simple("hello");
        assertEquals(ChatRequest.DEFAULT_TENANT, request.tenant());
        assertEquals(null, request.model());
        assertEquals(1, request.messages().size());
    }
}