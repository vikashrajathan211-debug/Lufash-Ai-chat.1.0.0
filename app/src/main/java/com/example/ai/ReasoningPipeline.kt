package com.example.ai

import com.example.data.model.AppSettings
import com.example.data.model.AttachmentItem
import com.example.data.model.AttachmentType
import com.example.data.model.ChatMessage
import com.example.data.model.PromptTool
import com.example.data.model.ResponseStyle
import com.google.firebase.ai.type.ThinkingLevel

enum class UserIntent(val label: String) {
    GENERAL_QA("General Q&A"),
    CODING_AND_DEBUG("Coding & Debugging"),
    MATH_AND_LOGIC("Math & Logic"),
    SCIENCE_AND_TECH("Science & Explanation"),
    COMPARATIVE_ANALYSIS("Comparative Analysis"),
    STEP_BY_STEP_TUTORIAL("Step-by-Step Guide"),
    WRITING_AND_CREATIVE("Writing & Creative"),
    PLANNING_AND_STRATEGY("Planning & Strategy"),
    PERSONAL_AND_EMOTIONAL("Personal & Emotional"),
    ROMANTIC_OR_ADULT("Mature / Romantic"),
    FOLLOW_UP("Contextual Follow-Up"),
    MULTIMODAL_ANALYSIS("Image / Document Analysis")
}

enum class ConversationTone(val label: String) {
    NEUTRAL("Neutral"),
    CASUAL("Casual"),
    PLAYFUL_HUMOR("Playful / Humorous"),
    EMPATHETIC("Empathetic / Sensitive"),
    TECHNICAL("Technical"),
    PROFESSIONAL("Professional"),
    ROMANTIC("Warm / Romantic")
}

enum class TaskComplexity(val label: String) {
    SIMPLE("Simple"),
    STANDARD("Standard"),
    COMPLEX("Complex"),
    EXPERT("Expert")
}

enum class ReasoningStrategy(val label: String, val guidance: String) {
    DIRECT(
        label = "Direct",
        guidance = "Give a crisp, accurate, natural answer immediately without padding or repeating the question."
    ),
    STRUCTURED(
        label = "Structured",
        guidance = "Organize the answer clearly with concise headings or bullet points and practical examples."
    ),
    STEP_BY_STEP(
        label = "Step-by-Step",
        guidance = "Break the problem into logical, verifiable numbered steps, double-checking calculations or assumptions before stating the final conclusion."
    ),
    CODE_AND_DEBUG(
        label = "Code & Debug",
        guidance = "Identify root cause clearly, provide complete idiomatic code in fenced language blocks, call out edge cases, and keep explanations practical."
    ),
    COMPARATIVE(
        label = "Comparative",
        guidance = "Compare options side-by-side (use a clean Markdown table when helpful) covering pros, cons, trade-offs, and a clear recommendation."
    ),
    CREATIVE(
        label = "Creative",
        guidance = "Deliver vivid, original, natural-sounding writing tailored to the requested mood, audience, and language."
    ),
    EMPATHETIC(
        label = "Empathetic",
        guidance = "Respond warmly, genuinely, and without judgment. Acknowledge feelings naturally before offering gentle, grounded perspective."
    ),
    COMPANION(
        label = "Companion",
        guidance = "Stay warm, expressive, natural, and conversational in flowing prose without stiff bullets or robotic filler."
    ),
    MULTIMODAL(
        label = "Multimodal",
        guidance = "Ground every observation strictly in the attached image(s), screenshot(s), PDF, DOCX, or text file. State clearly if any detail is unreadable or missing."
    )
}

enum class DetectedInputLanguage(val displayName: String) {
    ENGLISH("English"),
    HINDI("Hindi"),
    HINGLISH("Hinglish"),
    OTHER("Preferred Language")
}

data class RequestAnalysis(
    val intent: UserIntent,
    val tone: ConversationTone,
    val complexity: TaskComplexity,
    val strategy: ReasoningStrategy,
    val detectedLanguage: DetectedInputLanguage,
    val recommendedStyle: ResponseStyle,
    val thinkingLevel: ThinkingLevel,
    val recommendedMaxOutputTokens: Int,
    val isAmbiguous: Boolean,
    val stageLabel: String
) {
    fun toPromptDirective(): String = buildString {
        appendLine("[Request Analysis]")
        appendLine("- Intent: ${intent.label} | Tone: ${tone.label} | Complexity: ${complexity.label}")
        appendLine("- Strategy (${strategy.label}): ${strategy.guidance}")
        appendLine("- Detected language: ${detectedLanguage.displayName}. Reply naturally in the user's language/mix without awkward shifts.")
        if (tone == ConversationTone.PLAYFUL_HUMOR) {
            appendLine("- The user may be joking, teasing, or sarcastic—pick up on the humor naturally rather than taking it overly literally.")
        }
        if (isAmbiguous) {
            appendLine("- This prompt is slightly ambiguous: address the most likely interpretation usefully first, then ask one brief clarifying question if needed.")
        }
        append("- Never expose private internal reasoning chains or hidden analysis tags. Present clear conclusions, natural explanations, and verifiable steps.")
    }
}

/**
 * Intelligent request-processing pipeline for CHAT LUFASH Ultra Intelligence Brain 2.0.
 * Executes deterministic pre-flight analysis:
 * 1. Understands language & script (Hindi Devanagari / Hinglish / English).
 * 2. Classifies user intent and conversational mood/tone.
 * 3. Evaluates task complexity considering conversation context & attachments.
 * 4. Selects optimal ReasoningStrategy, ResponseStyle, safe ThinkingLevel, and token budget.
 * Never fabricates AI answers — strictly guides real model inference.
 */
object ReasoningPipeline {

    private val DEVANAGARI_REGEX = Regex("[\\u0900-\\u097F]")

    private val HINGLISH_MARKERS = setOf(
        "kya", "kaise", "kaisa", "kaisi", "kyu", "kyun", "nahi", "nhi", "haan", "han",
        "mera", "meri", "mere", "tera", "teri", "tum", "tumhe", "tumhara", "aap", "mujhe",
        "bahut", "bohot", "batao", "btao", "samjhao", "karo", "krna", "karna", "hoga",
        "hai", "hain", "tha", "thi", "raha", "rahi", "yaar", "bhai", "dost", "jaan",
        "achha", "accha", "theek", "thik", "mast", "pyar", "pyaar", "dil", "ishq",
        "suno", "dekho", "matlab", "lekin", "magar", "phir", "abhi", "aaj", "kal", "raat",
        "subah", "kitna", "kitni", "wala", "wali", "chahiye", "sakhte", "sakte", "hota"
    )

    private val CODING_KEYWORDS = setOf(
        "code", "kotlin", "java", "python", "javascript", "typescript", "compose",
        "android", "gradle", "bug", "error", "exception", "crash", "debug", "fix",
        "compile", "regex", "sql", "api", "json", "xml", "coroutine", "flow",
        "viewmodel", "room", "firestore", "algorithm", "function", "class", "refactor",
        "stacktrace", "build", "git", "html", "css", "react", "node", "docker"
    )

    private val MATH_KEYWORDS = setOf(
        "calculate", "solve", "equation", "integral", "derivative", "matrix", "algebra",
        "geometry", "probability", "statistics", "proof", "theorem", "formula", "percent",
        "percentage", "ratio", "compound", "interest", "math", "maths", "sum", "average"
    )

    private val SCIENCE_KEYWORDS = setOf(
        "quantum", "physics", "chemistry", "biology", "relativity", "gravity", "atom",
        "dna", "rna", "neuron", "astronomy", "universe", "evolution", "molecule",
        "thermodynamics", "electromagnetism", "science", "explain", "how does", "why does"
    )

    private val COMPARE_KEYWORDS = listOf(
        "vs", "versus", "compare", "comparison", "difference between", "better than",
        "pros and cons", "trade-off", "tradeoff", "which one should"
    )

    private val CREATIVE_KEYWORDS = setOf(
        "story", "poem", "poetry", "shayari", "script", "essay", "blog", "caption",
        "brainstorm", "novel", "dialogue", "lyric", "lyrics", "song", "creative", "joke"
    )

    private val PLANNING_KEYWORDS = listOf(
        "step by step", "step-by-step", "how to", "roadmap", "plan", "schedule",
        "tutorial", "guide", "checklist", "strategy", "architecture", "workflow"
    )

    private val EMOTIONAL_KEYWORDS = setOf(
        "sad", "lonely", "stressed", "anxious", "depressed", "hurt", "heartbreak",
        "breakup", "crying", "tired", "overwhelmed", "scared", "worried", "upset",
        "miss", "dukhi", "udaas", "akela", "tension", "pareshan", "hurt"
    )

    private val ROMANTIC_ADULT_KEYWORDS = setOf(
        "flirt", "romance", "romantic", "love", "kiss", "hug", "date", "dating",
        "crush", "relationship", "intimacy", "intimate", "consent", "sexual", "sex",
        "sensual", "desire", "passion", "contraception", "std", "sti", "libido",
        "foreplay", "partner", "bedroom", "naughty", "tease", "pyar", "pyaar", "jaan"
    )

    private val HUMOR_MARKERS = listOf(
        "haha", "hehe", "lol", "lmao", "rofl", "😂", "🤣", "😜", "😏", "just kidding", "jk", "sarcasm", "mazak"
    )

    private val PROFESSIONAL_MARKERS = listOf(
        "email", "cover letter", "resume", "cv", "proposal", "report", "memo",
        "meeting", "client", "formal", "linkedin", "interview", "presentation"
    )

    private val FOLLOW_UP_PHRASES = listOf(
        "that one", "this one", "above", "previous", "earlier", "same thing",
        "continue", "go on", "more detail", "elaborate", "explain again",
        "aur batao", "iske baare", "iska example", "fix it", "update it", "rewrite it"
    )

    fun analyze(
        mode: AiMode,
        prompt: String,
        historyMessages: List<ChatMessage>,
        attachments: List<AttachmentItem>,
        settings: AppSettings,
        activeTool: PromptTool?,
        config: AiModelConfig,
        isContinuation: Boolean = false
    ): RequestAnalysis {
        val trimmed = prompt.trim()
        val lower = trimmed.lowercase()
        val words = tokenize(lower)
        val hasDevanagari = DEVANAGARI_REGEX.containsMatchIn(trimmed)
        val hinglishHits = words.count { it in HINGLISH_MARKERS }
        val hasLatinLetters = trimmed.any { it in 'a'..'z' || it in 'A'..'Z' }

        val detectedLanguage = when {
            hasDevanagari && hasLatinLetters -> DetectedInputLanguage.HINGLISH
            hasDevanagari -> DetectedInputLanguage.HINDI
            hinglishHits >= 2 || (hinglishHits == 1 && settings.language.equals("Hinglish", ignoreCase = true)) ->
                DetectedInputLanguage.HINGLISH
            settings.language.equals("Hindi", ignoreCase = true) && trimmed.isBlank() -> DetectedInputLanguage.HINDI
            settings.language.equals("Hinglish", ignoreCase = true) && trimmed.isBlank() -> DetectedInputLanguage.HINGLISH
            settings.language.equals("English", ignoreCase = true) || trimmed.isNotBlank() -> DetectedInputLanguage.ENGLISH
            else -> DetectedInputLanguage.OTHER
        }

        val hasMedia = attachments.isNotEmpty()
        val hasPdfOrDoc = attachments.any {
            it.type == AttachmentType.FILE &&
                (it.name.endsWith(".pdf", true) || it.name.endsWith(".docx", true) || it.mimeType.contains("pdf"))
        }
        val hasCodeSignal = words.any { it in CODING_KEYWORDS } ||
            "```" in trimmed ||
            Regex("\\b(fun |class |def |const |let |var |SELECT |Exception)\\b").containsMatchIn(trimmed)
        val hasMathSignal = words.any { it in MATH_KEYWORDS } ||
            Regex("[0-9]+\\s*[+\\-*/^=]\\s*[0-9]+").containsMatchIn(trimmed)
        val hasCompareSignal = COMPARE_KEYWORDS.any { it in lower }
        val hasPlanningSignal = PLANNING_KEYWORDS.any { it in lower }
        val hasCreativeSignal = words.any { it in CREATIVE_KEYWORDS }
        val hasScienceSignal = words.any { it in SCIENCE_KEYWORDS } || "explain" in lower || "why " in lower
        val hasEmotionalSignal = words.any { it in EMOTIONAL_KEYWORDS }
        val hasRomanticSignal = words.any { it in ROMANTIC_ADULT_KEYWORDS }
        val hasHumorSignal = HUMOR_MARKERS.any { it in lower }
        val hasProfessionalSignal = PROFESSIONAL_MARKERS.any { it in lower }
        val hasFollowUpSignal = isContinuation ||
            (historyMessages.isNotEmpty() && (FOLLOW_UP_PHRASES.any { it in lower } || words.size <= 5))

        val intent = when {
            hasMedia -> UserIntent.MULTIMODAL_ANALYSIS
            mode == AiMode.GF && hasRomanticSignal -> UserIntent.ROMANTIC_OR_ADULT
            activeTool == PromptTool.CODE_MODE || hasCodeSignal -> UserIntent.CODING_AND_DEBUG
            hasMathSignal -> UserIntent.MATH_AND_LOGIC
            hasCompareSignal -> UserIntent.COMPARATIVE_ANALYSIS
            activeTool == PromptTool.STEP_BY_STEP || hasPlanningSignal -> UserIntent.PLANNING_AND_STRATEGY
            hasRomanticSignal -> UserIntent.ROMANTIC_OR_ADULT
            hasEmotionalSignal -> UserIntent.PERSONAL_AND_EMOTIONAL
            hasCreativeSignal -> UserIntent.WRITING_AND_CREATIVE
            hasFollowUpSignal -> UserIntent.FOLLOW_UP
            hasScienceSignal -> UserIntent.SCIENCE_AND_TECH
            else -> UserIntent.GENERAL_QA
        }

        val tone = when {
            mode == AiMode.GF -> if (hasEmotionalSignal) ConversationTone.EMPATHETIC else ConversationTone.ROMANTIC
            hasRomanticSignal -> ConversationTone.ROMANTIC
            hasEmotionalSignal -> ConversationTone.EMPATHETIC
            hasHumorSignal -> ConversationTone.PLAYFUL_HUMOR
            hasProfessionalSignal -> ConversationTone.PROFESSIONAL
            intent == UserIntent.CODING_AND_DEBUG || intent == UserIntent.MATH_AND_LOGIC -> ConversationTone.TECHNICAL
            hinglishHits >= 1 || words.size <= 8 -> ConversationTone.CASUAL
            else -> ConversationTone.NEUTRAL
        }

        val complexityScore = buildComplexityScore(
            trimmed = trimmed,
            wordCount = words.size,
            historySize = historyMessages.size,
            hasMedia = hasMedia,
            hasPdfOrDoc = hasPdfOrDoc,
            hasCodeSignal = hasCodeSignal,
            hasMathSignal = hasMathSignal,
            hasCompareSignal = hasCompareSignal,
            activeTool = activeTool
        )

        val complexity = when {
            complexityScore >= 6 -> TaskComplexity.EXPERT
            complexityScore >= 4 -> TaskComplexity.COMPLEX
            complexityScore >= 2 -> TaskComplexity.STANDARD
            else -> TaskComplexity.SIMPLE
        }

        val strategy = when {
            hasMedia -> ReasoningStrategy.MULTIMODAL
            activeTool == PromptTool.CODE_MODE || intent == UserIntent.CODING_AND_DEBUG -> ReasoningStrategy.CODE_AND_DEBUG
            activeTool == PromptTool.STEP_BY_STEP || intent == UserIntent.MATH_AND_LOGIC -> ReasoningStrategy.STEP_BY_STEP
            activeTool == PromptTool.DEEP_RESEARCH || intent == UserIntent.COMPARATIVE_ANALYSIS -> ReasoningStrategy.COMPARATIVE
            activeTool == PromptTool.CONCISE_MODE -> ReasoningStrategy.DIRECT
            mode == AiMode.GF -> ReasoningStrategy.COMPANION
            tone == ConversationTone.EMPATHETIC -> ReasoningStrategy.EMPATHETIC
            intent == UserIntent.WRITING_AND_CREATIVE -> ReasoningStrategy.CREATIVE
            intent == UserIntent.PLANNING_AND_STRATEGY || complexity >= TaskComplexity.COMPLEX -> ReasoningStrategy.STRUCTURED
            else -> ReasoningStrategy.DIRECT
        }

        val recommendedStyle = when {
            activeTool == PromptTool.CONCISE_MODE -> ResponseStyle.CONCISE
            activeTool == PromptTool.CODE_MODE -> ResponseStyle.TECHNICAL
            activeTool == PromptTool.DEEP_RESEARCH -> ResponseStyle.EXPERT
            settings.responseStyle != ResponseStyle.BALANCED -> settings.responseStyle
            intent == UserIntent.CODING_AND_DEBUG || intent == UserIntent.MATH_AND_LOGIC -> ResponseStyle.TECHNICAL
            tone == ConversationTone.PROFESSIONAL -> ResponseStyle.PROFESSIONAL
            intent == UserIntent.WRITING_AND_CREATIVE -> ResponseStyle.CREATIVE
            mode == AiMode.GF || tone == ConversationTone.EMPATHETIC || tone == ConversationTone.ROMANTIC -> ResponseStyle.FRIENDLY
            complexity >= TaskComplexity.COMPLEX -> ResponseStyle.DETAILED
            else -> ResponseStyle.BALANCED
        }

        // gemini-4-hydrogen supports LOW, MEDIUM, HIGH (never MINIMAL!)
        val thinkingLevel = when {
            activeTool == PromptTool.CONCISE_MODE || complexity == TaskComplexity.SIMPLE -> ThinkingLevel.LOW
            complexity == TaskComplexity.EXPERT || activeTool == PromptTool.DEEP_RESEARCH || intent == UserIntent.MATH_AND_LOGIC ->
                ThinkingLevel.MEDIUM
            else -> config.primaryThinkingLevel
        }

        val maxOutputTokens = when {
            activeTool == PromptTool.CONCISE_MODE -> 1_536
            complexity == TaskComplexity.EXPERT || activeTool == PromptTool.DEEP_RESEARCH || activeTool == PromptTool.CODE_MODE ->
                config.maxComplexOutputTokens
            complexity == TaskComplexity.COMPLEX -> 6_144
            else -> config.maxOutputTokens
        }

        val isAmbiguous = !hasMedia && !isContinuation && historyMessages.isEmpty() &&
            words.size in 1..3 &&
            intent in setOf(UserIntent.GENERAL_QA, UserIntent.SCIENCE_AND_TECH) &&
            lower !in setOf("hi", "hello", "hey", "namaste", "hii", "yo", "sup", "good morning", "good night")

        val stageLabel = when (strategy) {
            ReasoningStrategy.MULTIMODAL -> "Analyzing attachment…"
            ReasoningStrategy.CODE_AND_DEBUG -> "Analyzing code…"
            ReasoningStrategy.COMPARATIVE -> "Comparing options…"
            ReasoningStrategy.STEP_BY_STEP -> "Working through steps…"
            ReasoningStrategy.COMPANION -> "Typing…"
            else -> if (complexity >= TaskComplexity.COMPLEX) "Reasoning deeply…" else "Thinking…"
        }

        return RequestAnalysis(
            intent = intent,
            tone = tone,
            complexity = complexity,
            strategy = strategy,
            detectedLanguage = detectedLanguage,
            recommendedStyle = recommendedStyle,
            thinkingLevel = thinkingLevel,
            recommendedMaxOutputTokens = maxOutputTokens,
            isAmbiguous = isAmbiguous,
            stageLabel = stageLabel
        )
    }

    private fun buildComplexityScore(
        trimmed: String,
        wordCount: Int,
        historySize: Int,
        hasMedia: Boolean,
        hasPdfOrDoc: Boolean,
        hasCodeSignal: Boolean,
        hasMathSignal: Boolean,
        hasCompareSignal: Boolean,
        activeTool: PromptTool?
    ): Int {
        var score = 0
        if (wordCount >= 18) score += 1
        if (wordCount >= 45) score += 2
        if (trimmed.count { it == '?' } >= 2) score += 1
        if (historySize >= 6) score += 1
        if (hasMedia) score += 1
        if (hasPdfOrDoc) score += 2
        if (hasCodeSignal) score += 2
        if (hasMathSignal) score += 2
        if (hasCompareSignal) score += 2
        if (activeTool == PromptTool.DEEP_RESEARCH || activeTool == PromptTool.CODE_MODE) score += 2
        if (activeTool == PromptTool.STEP_BY_STEP) score += 1
        if (activeTool == PromptTool.CONCISE_MODE) score -= 2
        return score.coerceAtLeast(0)
    }

    fun tokenize(text: String): List<String> =
        text.lowercase()
            .split(Regex("[^a-zA-Z0-9\\u0900-\\u097F]+"))
            .filter { it.length >= 2 }
}
