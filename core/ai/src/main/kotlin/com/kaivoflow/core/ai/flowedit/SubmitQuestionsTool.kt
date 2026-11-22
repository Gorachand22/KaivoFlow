package com.kaivoflow.core.ai.flowedit

import com.kaivoflow.core.ai.AgentTool
import com.kaivoflow.core.ai.ToolOutcome
import com.kaivoflow.core.ai.ToolRisk

data class PlannerQuestion(
    val id: String,
    val question: String,
    val type: String = "single", // "single", "multi", "text"
    val options: List<String> = emptyList(),
)

data class QuestionResponse(
    val questionId: String,
    val question: String,
    val selectedOptions: List<String> = emptyList(),
    val customText: String? = null,
    val skipped: Boolean = false,
)

class SubmitQuestionsTool(
    private val onQuestionsSubmitted: (introMessage: String?, questions: List<PlannerQuestion>) -> Unit = { _, _ -> },
) : AgentTool {
    override val name: String = "submit_questions"
    override val description: String = """
        Ask clarifying questions before proceeding with node discovery or workflow building. Use when:
        - The user request is ambiguous, broad, or has multiple interpretations
        - Key information is missing (which service, what trigger, what threshold, what destination)
        - You would need to make assumptions the user might disagree with
        
        Maximum 5 questions. Provide specific, meaningful options where possible.
        IMPORTANT: Never include "Other" as an option — the UI automatically adds an "Other" free-text input to every question. Only include specific, meaningful options.
    """.trimIndent()

    override val parameters: Map<String, Any?> = mapOf(
        "type" to "object",
        "properties" to mapOf(
            "introMessage" to mapOf(
                "type" to "string",
                "description" to "Brief friendly context explaining why you are asking these questions."
            ),
            "questions" to mapOf(
                "type" to "array",
                "description" to "List of 1 to 5 clarifying questions with options.",
                "items" to mapOf(
                    "type" to "object",
                    "properties" to mapOf(
                        "id" to mapOf("type" to "string", "description" to "Unique question ID"),
                        "question" to mapOf("type" to "string", "description" to "The question text"),
                        "type" to mapOf("type" to "string", "enum" to listOf("single", "multi", "text")),
                        "options" to mapOf(
                            "type" to "array",
                            "items" to mapOf("type" to "string"),
                            "description" to "Predefined choices (do NOT include 'Other')."
                        ),
                    ),
                    "required" to listOf("id", "question", "type")
                )
            )
        ),
        "required" to listOf("questions")
    )

    override val risk: ToolRisk = ToolRisk.Read

    @Suppress("UNCHECKED_CAST")
    override suspend fun execute(arguments: Map<String, Any?>): ToolOutcome {
        val introMessage = arguments["introMessage"] as? String
        val rawQuestions = arguments["questions"] as? List<Map<String, Any?>> ?: emptyList()
        val questions = rawQuestions.map { q ->
            val id = q["id"]?.toString() ?: java.util.UUID.randomUUID().toString()
            val text = q["question"]?.toString() ?: ""
            val type = q["type"]?.toString() ?: "single"
            val options = (q["options"] as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList()
            PlannerQuestion(id, text, type, options)
        }

        if (questions.isEmpty()) {
            return ToolOutcome("Error: No questions provided.", isError = true)
        }

        onQuestionsSubmitted(introMessage, questions)

        val questionsSummary = questions.joinToString("\n") { q ->
            "- ${q.question} (${q.type}): [${q.options.joinToString(", ")}]"
        }
        return ToolOutcome(
            "Clarifying questions presented to the user:\n$questionsSummary\n\nAwaiting user selections in chat UI. Explain politely to the user what options were presented."
        )
    }
}
