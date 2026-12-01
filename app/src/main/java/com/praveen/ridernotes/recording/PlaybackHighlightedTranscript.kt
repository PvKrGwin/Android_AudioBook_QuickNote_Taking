package com.praveen.ridernotes.recording

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit

@Composable
internal fun PlaybackHighlightedTranscript(
    transcript: String,
    segments: List<TranscriptSegment>,
    positionMs: Long?,
    fontSize: TextUnit = TextUnit.Unspecified
) {
    if (positionMs == null || segments.isEmpty()) {
        Text(transcript, fontSize = fontSize)
        return
    }

    val activeIndex = segments.indexOfLast { positionMs >= it.startMs }
        .coerceAtLeast(0)
        .coerceAtMost(segments.lastIndex)
    val activeSegment = segments[activeIndex]
    val segmentWords = Regex("""\S+""").findAll(activeSegment.text).toList()
    val segmentDuration = (activeSegment.endMs - activeSegment.startMs).coerceAtLeast(1L)
    val segmentProgress =
        ((positionMs - activeSegment.startMs).toDouble() / segmentDuration.toDouble())
            .coerceIn(0.0, 0.999999)
    val activeWord = if (segmentWords.isEmpty()) {
        null
    } else {
        segmentWords[(segmentProgress * segmentWords.size).toInt()].range
    }

    Text(
        text = buildAnnotatedString {
            segments.forEachIndexed { index, segment ->
                if (index > 0) append(" ")
                val segmentStart = length
                append(segment.text)
                if (index == activeIndex && activeWord != null) {
                    addStyle(
                        SpanStyle(
                            background = Color(0xFFFFE082),
                            color = Color(0xFF1F1F1F),
                            fontWeight = FontWeight.Bold
                        ),
                        start = segmentStart + activeWord.first,
                        end = segmentStart + activeWord.last + 1
                    )
                }
            }
        },
        fontSize = fontSize
    )
}
