package com.barelyhuman.kamal.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

/** A piece of a message: prose (may hold `inline code`) or a fenced code block. */
internal sealed interface MessagePart {
    data class Prose(val text: String) : MessagePart
    data class Code(val text: String) : MessagePart
}

private val inlineCode = Regex("`([^`\n]+)`")

/**
 * Splits on triple-backtick fences. An unclosed fence runs to the end, so a reply still streaming shows as a block.
 * A language tag on the opening line is dropped. No other markdown.
 */
internal fun splitMessage(text: String): List<MessagePart> {
    val parts = mutableListOf<MessagePart>()
    var rest = text
    while (true) {
        val open = rest.indexOf("```")
        if (open < 0) break
        if (open > 0) parts += MessagePart.Prose(rest.substring(0, open))
        var body = rest.substring(open + 3)
        val close = body.indexOf("```")
        val next: String
        if (close >= 0) { next = body.substring(close + 3); body = body.substring(0, close) } else next = ""
        val firstLine = body.substringBefore('\n', missingDelimiterValue = "")
        if (body.contains('\n') && firstLine.trim().matches(Regex("[A-Za-z0-9_+#.-]*"))) body = body.substringAfter('\n')
        parts += MessagePart.Code(body.trim('\n'))
        rest = next.removePrefix("\n")
    }
    if (rest.isNotEmpty() || parts.isEmpty()) parts += MessagePart.Prose(rest)
    return parts
}

/** Turns single-backtick spans into code-styled runs. Unpaired backticks stay as typed. */
fun codeAnnotated(text: String, codeStyle: SpanStyle, codeBackground: androidx.compose.ui.graphics.Color): AnnotatedString =
    buildAnnotatedString {
        var at = 0
        for (m in inlineCode.findAll(text)) {
            append(text.substring(at, m.range.first))
            withStyle(codeStyle.copy(background = codeBackground)) { append(m.groupValues[1]) }
            at = m.range.last + 1
        }
        append(text.substring(at))
    }

/** One chat message. Mine is a `fill` bubble with a 6dp tail; Kamal's is plain text. */
@Composable
fun Bubble(text: String, mine: Boolean) {
    val k = MaterialTheme.kamal
    val ink = MaterialTheme.colorScheme.onBackground
    val prose = if (mine) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge
    val code = KamalType.code
    val parts = remember(text) { splitMessage(text) }
    val spoken = (if (mine) "You said: " else "Kamal said: ") + text
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val body: @Composable () -> Unit = {
            SelectionContainer {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (part in parts) when (part) {
                        is MessagePart.Prose -> Text(
                            codeAnnotated(part.text, code.toSpanStyle(), k.fill),
                            style = prose, color = ink,
                        )
                        is MessagePart.Code -> CodeBlock(part.text, k.inset, ink, code = KamalType.codeBlock)
                    }
                }
            }
        }
        if (mine) {
            Column(
                Modifier.align(Alignment.CenterEnd).widthIn(max = maxWidth * 0.8f)
                    .semantics(mergeDescendants = true) { contentDescription = spoken }
                    .clip(bubbleShape(true)).background(k.fill).padding(horizontal = 14.dp, vertical = 10.dp),
            ) { body() }
        } else {
            Column(
                Modifier.align(Alignment.CenterStart).widthIn(max = maxWidth * 0.92f)
                    .semantics(mergeDescendants = true) { contentDescription = spoken },
            ) { body() }
        }
    }
}

@Composable
private fun CodeBlock(text: String, background: androidx.compose.ui.graphics.Color, ink: androidx.compose.ui.graphics.Color, code: TextStyle) {
    Text(
        text, style = code, color = ink, softWrap = false,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(background)
            .horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 10.dp),
    )
}
