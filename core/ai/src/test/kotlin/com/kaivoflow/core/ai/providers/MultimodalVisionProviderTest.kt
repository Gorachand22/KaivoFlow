package com.kaivoflow.core.ai.providers

import com.kaivoflow.core.ai.ApiKey
import com.kaivoflow.core.ai.ChatAttachment
import com.kaivoflow.core.ai.ChatMessage
import com.kaivoflow.core.ai.ChatRequest
import com.kaivoflow.core.ai.EndpointPolicy
import com.kaivoflow.core.ai.FakeGateway
import com.kaivoflow.core.ai.ModelConfig
import com.kaivoflow.core.ai.ProviderKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultimodalVisionProviderTest {

    private val sampleAttachment = ChatAttachment(
        id = "att_1",
        mediaType = "image/png",
        base64Data = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==",
        fileName = "screenshot_error.png",
    )

    @Test
    fun openAiFormatsMultimodalImageUrlContent() {
        val config = ModelConfig(
            provider = ProviderKind.OpenAiCompatible,
            model = "gpt-4o",
            baseUrl = "https://api.openai.com/v1",
            apiKey = ApiKey("mock-key"),
        )
        val client = OpenAiProviderClient(FakeGateway(), config)

        val userMsg = ChatMessage.user(
            text = "Here is the error screenshot",
            attachments = listOf(sampleAttachment),
        )
        val request = ChatRequest(system = null, messages = listOf(userMsg))

        // Reflection or test access to buildCall
        val method = OpenAiProviderClient::class.java.getDeclaredMethod("buildCall", ChatRequest::class.java, Boolean::class.javaPrimitiveType)
        method.isAccessible = true
        val wireCall = method.invoke(client, request, false) as com.kaivoflow.core.ai.WireCall

        val messages = wireCall.body["messages"] as List<Map<String, Any?>>
        assertEquals(1, messages.size)
        val userContent = messages[0]["content"] as List<Map<String, Any?>>

        assertEquals(2, userContent.size)
        assertEquals("text", userContent[0]["type"])
        assertEquals("Here is the error screenshot", userContent[0]["text"])

        assertEquals("image_url", userContent[1]["type"])
        val imageUrlMap = userContent[1]["image_url"] as Map<String, Any?>
        assertTrue((imageUrlMap["url"] as String).startsWith("data:image/png;base64,iVBOR"))
    }

    @Test
    fun anthropicFormatsMultimodalImageContent() {
        val config = ModelConfig(
            provider = ProviderKind.Anthropic,
            model = "claude-3-5-sonnet-20241022",
            baseUrl = "https://api.anthropic.com",
            apiKey = ApiKey("mock-key"),
        )
        val client = AnthropicProviderClient(FakeGateway(), config)

        val userMsg = ChatMessage.user(
            text = "Analyze this UI",
            attachments = listOf(sampleAttachment),
        )
        val request = ChatRequest(system = null, messages = listOf(userMsg))

        val method = AnthropicProviderClient::class.java.getDeclaredMethod("buildCall", ChatRequest::class.java, Boolean::class.javaPrimitiveType)
        method.isAccessible = true
        val wireCall = method.invoke(client, request, false) as com.kaivoflow.core.ai.WireCall

        val messages = wireCall.body["messages"] as List<Map<String, Any?>>
        val blocks = messages[0]["content"] as List<Map<String, Any?>>

        assertEquals(2, blocks.size)
        assertEquals("image", blocks[0]["type"])
        val source = blocks[0]["source"] as Map<String, Any?>
        assertEquals("base64", source["type"])
        assertEquals("image/png", source["media_type"])
        assertTrue((source["data"] as String).startsWith("iVBOR"))

        assertEquals("text", blocks[1]["type"])
        assertEquals("Analyze this UI", blocks[1]["text"])
    }

    @Test
    fun geminiFormatsMultimodalInlineData() {
        val config = ModelConfig(
            provider = ProviderKind.Gemini,
            model = "gemini-2.0-flash",
            baseUrl = "https://generativelanguage.googleapis.com",
            apiKey = ApiKey("mock-key"),
        )
        val client = GeminiProviderClient(FakeGateway(), config)

        val userMsg = ChatMessage.user(
            text = "Explain screenshot",
            attachments = listOf(sampleAttachment),
        )
        val request = ChatRequest(system = null, messages = listOf(userMsg))

        val method = GeminiProviderClient::class.java.getDeclaredMethod("buildCall", ChatRequest::class.java, Boolean::class.javaPrimitiveType)
        method.isAccessible = true
        val wireCall = method.invoke(client, request, false) as com.kaivoflow.core.ai.WireCall

        val contents = wireCall.body["contents"] as List<Map<String, Any?>>
        val parts = contents[0]["parts"] as List<Map<String, Any?>>

        assertEquals(2, parts.size)
        val inlineData = parts[0]["inlineData"] as Map<String, Any?>
        assertEquals("image/png", inlineData["mimeType"])
        assertTrue((inlineData["data"] as String).startsWith("iVBOR"))

        assertEquals("Explain screenshot", parts[1]["text"])
    }

    @Test
    fun ollamaFormatsMultimodalImagesList() {
        val config = ModelConfig(
            provider = ProviderKind.Ollama,
            model = "llama3.2-vision",
            baseUrl = "http://localhost:11434",
            policy = EndpointPolicy(allowLoopback = true),
        )
        val client = OllamaProviderClient(FakeGateway(), config)

        val userMsg = ChatMessage.user(
            text = "Inspect locally",
            attachments = listOf(sampleAttachment),
        )
        val request = ChatRequest(system = null, messages = listOf(userMsg))

        val method = OllamaProviderClient::class.java.getDeclaredMethod("buildCall", ChatRequest::class.java, Boolean::class.javaPrimitiveType)
        method.isAccessible = true
        val wireCall = method.invoke(client, request, false) as com.kaivoflow.core.ai.WireCall

        val messages = wireCall.body["messages"] as List<Map<String, Any?>>
        val userMap = messages[0]
        assertEquals("Inspect locally", userMap["content"])
        val images = userMap["images"] as List<String>
        assertEquals(1, images.size)
        assertTrue(images[0].startsWith("iVBOR"))
    }
}
