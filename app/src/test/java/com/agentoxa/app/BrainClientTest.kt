package com.agentoxa.app

import org.junit.Assert.assertEquals
import org.junit.Test

class BrainClientTest {

    @Test
    fun bareHostGetsChatCompletions() {
        assertEquals(
            "https://proxy.example.com/chat/completions",
            BrainClient.chatUrl("https://proxy.example.com")
        )
        assertEquals(
            "https://proxy.example.com/chat/completions",
            BrainClient.chatUrl("https://proxy.example.com/")
        )
    }

    @Test
    fun v1SuffixIsStripped() {
        assertEquals(
            "https://proxy.example.com/chat/completions",
            BrainClient.chatUrl("https://proxy.example.com/v1")
        )
        assertEquals(
            "https://proxy.example.com/chat/completions",
            BrainClient.chatUrl("https://proxy.example.com/v1/chat/completions")
        )
    }

    @Test
    fun fullRouteIsKept() {
        assertEquals(
            "https://proxy.example.com/chat/completions",
            BrainClient.chatUrl("  https://proxy.example.com/chat/completions  ")
        )
    }
}
