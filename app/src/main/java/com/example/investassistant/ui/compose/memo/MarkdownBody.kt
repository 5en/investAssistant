package com.example.investassistant.ui.compose.memo

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.investassistant.ui.theme.BrandGreen

/**
 * 轻量 Markdown 渲染（无第三方依赖）。
 * 支持：标题、粗体、斜体、删除线、行内代码、代码块、引用、有序/无序列表、分割线、链接。
 * 未支持或不完整的语法按原文展示，不做报错。
 */
@Composable
fun MarkdownBody(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color(0xFF444444)
) {
    val blocks = remember(text) { parseMarkdownBlocks(text) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        blocks.forEach { block ->
            when (block) {
                is MdBlock.Heading -> Text(
                    annotatedInline(block.text),
                    fontSize = when (block.level) {
                        1 -> 20.sp
                        2 -> 18.sp
                        3 -> 16.sp
                        else -> 15.sp
                    },
                    fontWeight = FontWeight.Bold,
                    lineHeight = 26.sp,
                    color = Color(0xFF222222),
                    modifier = Modifier.padding(top = 4.dp)
                )

                is MdBlock.Paragraph -> Text(
                    annotatedInline(block.text),
                    fontSize = 15.sp,
                    lineHeight = 24.sp,
                    color = color
                )

                is MdBlock.Bullet -> ListRow(block.level, "•", block.text, color)

                is MdBlock.Ordered -> ListRow(block.level, "${block.number}.", block.text, color)

                is MdBlock.Quote -> Row(
                    Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min)
                        .padding(vertical = 2.dp)
                ) {
                    Box(
                        Modifier
                            .width(3.dp)
                            .fillMaxHeight()
                            .background(Color(0xFFBDBDBD), RoundedCornerShape(2.dp))
                    )
                    Text(
                        annotatedInline(block.text),
                        fontSize = 14.sp,
                        lineHeight = 22.sp,
                        color = Color(0xFF777777),
                        modifier = Modifier.padding(start = 10.dp)
                    )
                }

                is MdBlock.CodeBlock -> Box(
                    Modifier
                        .fillMaxWidth()
                        .background(Color(0xFFF5F5F5), RoundedCornerShape(8.dp))
                        .padding(10.dp)
                ) {
                    Text(
                        block.code,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                        color = Color(0xFF37474F)
                    )
                }

                MdBlock.Rule -> HorizontalDivider(
                    color = Color(0xFFE0E0E0),
                    modifier = Modifier.padding(vertical = 6.dp)
                )
            }
        }
    }
}

/** 去掉 Markdown 语法符号，用于列表卡片的纯文本预览 */
fun markdownToPlain(text: String): String {
    if (text.isBlank()) return ""
    return text
        .replace(Regex("(?m)^\\s{0,3}#{1,6}\\s+"), "")
        .replace(Regex("(?m)^\\s{0,3}>\\s?"), "")
        .replace(Regex("(?m)^\\s*[-*+]\\s+"), "")
        .replace(Regex("(?m)^\\s*\\d+[.)]\\s+"), "")
        .replace(Regex("(?m)^\\s*(?:-{3,}|\\*{3,})\\s*$"), "")
        .replace("```", " ")
        .replace(Regex("!\\[([^\\]]*)\\]\\([^)]*\\)"), "$1")
        .replace(Regex("\\[([^\\]]*)\\]\\([^)]*\\)"), "$1")
        .replace(Regex("[`*_~]+"), "")
        .replace(Regex("\\s+"), " ")
        .trim()
}

@Composable
private fun ListRow(level: Int, marker: String, text: String, color: Color) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = (level.coerceAtMost(3) * 14).dp)
    ) {
        Text(
            marker,
            fontSize = 15.sp,
            lineHeight = 24.sp,
            color = color,
            modifier = Modifier.width(22.dp)
        )
        Text(
            annotatedInline(text),
            fontSize = 15.sp,
            lineHeight = 24.sp,
            color = color,
            modifier = Modifier.weight(1f)
        )
    }
}

// ---------- 块级解析 ----------

private sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class Bullet(val level: Int, val text: String) : MdBlock
    data class Ordered(val level: Int, val number: Int, val text: String) : MdBlock
    data class Quote(val text: String) : MdBlock
    data class CodeBlock(val code: String) : MdBlock
    object Rule : MdBlock
}

private val headingRegex = Regex("^(#{1,6})\\s+(.*)$")
private val bulletRegex = Regex("^(\\s*)[-*+]\\s+(.*)$")
private val orderedRegex = Regex("^(\\s*)(\\d+)[.)]\\s+(.*)$")
private val ruleRegex = Regex("^\\s{0,3}(?:-{3,}|\\*{3,}|_{3,})\\s*$")

private fun parseMarkdownBlocks(src: String): List<MdBlock> {
    val blocks = mutableListOf<MdBlock>()
    val lines = src.replace("\r\n", "\n").split('\n')
    var i = 0
    val paragraph = StringBuilder()

    fun flushParagraph() {
        if (paragraph.isNotEmpty()) {
            blocks += MdBlock.Paragraph(paragraph.toString().trim())
            paragraph.clear()
        }
    }

    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()
        when {
            trimmed.startsWith("```") -> {
                flushParagraph()
                val code = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trim().startsWith("```")) {
                    if (code.isNotEmpty()) code.append('\n')
                    code.append(lines[i])
                    i++
                }
                blocks += MdBlock.CodeBlock(code.toString())
            }

            ruleRegex.matches(line) -> {
                flushParagraph()
                blocks += MdBlock.Rule
            }

            headingRegex.matches(trimmed) -> {
                flushParagraph()
                val m = headingRegex.find(trimmed)!!
                blocks += MdBlock.Heading(
                    m.groupValues[1].length,
                    m.groupValues[2].trim()
                )
            }

            trimmed.startsWith(">") -> {
                flushParagraph()
                blocks += MdBlock.Quote(trimmed.removePrefix(">").trim())
            }

            bulletRegex.matches(line) -> {
                flushParagraph()
                val m = bulletRegex.find(line)!!
                blocks += MdBlock.Bullet(
                    m.groupValues[1].length / 2,
                    m.groupValues[2].trim()
                )
            }

            orderedRegex.matches(line) -> {
                flushParagraph()
                val m = orderedRegex.find(line)!!
                blocks += MdBlock.Ordered(
                    m.groupValues[1].length / 2,
                    m.groupValues[2].toIntOrNull() ?: 1,
                    m.groupValues[3].trim()
                )
            }

            trimmed.isEmpty() -> flushParagraph()

            else -> {
                if (paragraph.isNotEmpty()) paragraph.append(' ')
                paragraph.append(trimmed)
            }
        }
        i++
    }
    flushParagraph()
    return blocks
}

// ---------- 行内解析 ----------

private fun annotatedInline(text: String): AnnotatedString = buildAnnotatedString {
    var i = 0
    val n = text.length

    fun findClose(marker: String, from: Int): Int = text.indexOf(marker, from)

    while (i < n) {
        when {
            // 行内代码 `code`
            text.startsWith("`", i) -> {
                val end = findClose("`", i + 1)
                if (end > i) {
                    pushStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            background = Color(0xFFF0F0F0),
                            color = Color(0xFF37474F)
                        )
                    )
                    append(text.substring(i + 1, end))
                    pop()
                    i = end + 1
                } else {
                    append(text[i]); i++
                }
            }

            // 粗体 **text** 或 __text__
            text.startsWith("**", i) || text.startsWith("__", i) -> {
                val marker = text.substring(i, i + 2)
                val end = findClose(marker, i + 2)
                if (end > i + 2) {
                    pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                    append(text.substring(i + 2, end))
                    pop()
                    i = end + 2
                } else {
                    append(text[i]); i++
                }
            }

            // 删除线 ~~text~~
            text.startsWith("~~", i) -> {
                val end = findClose("~~", i + 2)
                if (end > i + 2) {
                    pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough))
                    append(text.substring(i + 2, end))
                    pop()
                    i = end + 2
                } else {
                    append(text[i]); i++
                }
            }

            // 斜体 *text* 或 _text_
            text.startsWith("*", i) || text.startsWith("_", i) -> {
                val marker = text[i].toString()
                val end = findClose(marker, i + 1)
                if (end > i + 1) {
                    pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                    append(text.substring(i + 1, end))
                    pop()
                    i = end + 1
                } else {
                    append(text[i]); i++
                }
            }

            // 链接 [text](url)
            text.startsWith("[", i) -> {
                val close = text.indexOf("](", i + 1)
                val end = if (close > i) text.indexOf(')', close + 2) else -1
                if (close > i && end > close) {
                    val label = text.substring(i + 1, close)
                    val url = text.substring(close + 2, end)
                    val start = length
                    pushStyle(
                        SpanStyle(
                            color = BrandGreen,
                            textDecoration = TextDecoration.Underline
                        )
                    )
                    append(label)
                    pop()
                    if (url.isNotBlank()) {
                        addLink(LinkAnnotation.Url(url), start, length)
                    }
                    i = end + 1
                } else {
                    append(text[i]); i++
                }
            }

            else -> {
                append(text[i]); i++
            }
        }
    }
}
