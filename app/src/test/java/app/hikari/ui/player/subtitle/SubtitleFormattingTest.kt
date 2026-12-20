package app.hikari.ui.player.subtitle

import android.graphics.Color
import android.graphics.Typeface
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.SubtitleParser.OutputOptions
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hikari.TestApp
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Actual Hikari extractor parser factory with in-memory complete subtitle samples. */
@RunWith(AndroidJUnit4::class)
@Config(sdk=[35],application=TestApp::class)
class SubtitleFormattingTest {
    private fun parse(
        mime:String,
        sample:String,
        options:OutputOptions=OutputOptions.allCues(),
        initialization:List<ByteArray> = emptyList(),
        padded:Boolean = false,
    ):List<CuesWithTiming> {
        val format=Format.Builder().setSampleMimeType(mime).setInitializationData(initialization).build()
        assertTrue(HikariSubtitleParserFactory.supportsFormat(format))
        val parser=HikariSubtitleParserFactory.create(format)
        val payload=sample.encodeToByteArray()
        val before=if(padded)"outside the byte slice, текст\n".encodeToByteArray() else byteArrayOf()
        val after=if(padded)"outside the byte slice, хвост\n".encodeToByteArray() else byteArrayOf()
        val events=mutableListOf<CuesWithTiming>()
        parser.parse(before+payload+after,before.size,payload.size,options,events::add)
        return events.filter{it.cues.isNotEmpty()}
    }

    private fun cue(mime:String,input:String,startUs:Long=1_000_000L,lengthUs:Long=2_000_000L,
        padded:Boolean=false):CharSequence {
        val event=parse(mime,input,padded=padded).single()
        assertEquals(startUs,event.startTimeUs)
        assertEquals(lengthUs,event.durationUs)
        return requireNotNull(event.cues.single().text)
    }

    private fun flags(text:CharSequence,word:String):Int {
        val at=text.toString().indexOf(word)
        assertTrue("$word absent from $text",at>=0)
        if(text !is Spanned)return 0
        return text.getSpans(at,at+word.length,StyleSpan::class.java).fold(0){bits,span->
            if(text.getSpanStart(span)<=at && text.getSpanEnd(span)>=at+word.length)bits or span.style else bits
        }
    }

    private fun colors(text:CharSequence,word:String):List<Int> {
        val at=text.toString().indexOf(word)
        assertTrue("$word absent from $text",at>=0)
        if(text !is Spanned)return emptyList()
        return text.getSpans(at,at+word.length,ForegroundColorSpan::class.java)
            .filter{text.getSpanStart(it)<=at && text.getSpanEnd(it)>=at+word.length}.map{it.foregroundColor}
    }

    private fun srt(body:String)="1\n00:00:01,000 --> 00:00:03,000\n$body\n\n"
    private fun vtt(body:String)="WEBVTT\n\n00:00:01.100 --> 00:00:03.250\n$body\n\n"
    private val assHeader="""
        [Script Info]
        ScriptType: v4.00+
        PlayResX: 640
        PlayResY: 360
        [V4+ Styles]
        Format: Name,Fontname,Fontsize,PrimaryColour,SecondaryColour,OutlineColour,BackColour,Bold,Italic,Underline,StrikeOut,ScaleX,ScaleY,Spacing,Angle,BorderStyle,Outline,Shadow,Alignment,MarginL,MarginR,MarginV,Encoding
        Style: Default,Arial,24,&H00FFFFFF,&H000000FF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,1,0,8,10,10,10,1
        Style: Accent,Arial,24,&H00FF0000,&H000000FF,&H00000000,&H00000000,-1,-1,0,0,100,100,0,0,1,1,0,8,10,10,10,1
        [Events]
        Format: Layer,Start,End,Style,Name,MarginL,MarginR,MarginV,Effect,Text
    """.trimIndent()
    private fun ass(body:String,style:String="Default")=
        "$assHeader\nDialogue: 0,0:00:01.00,0:00:03.00,$style,,0,0,0,,$body\n"

    @Test fun subRipKeepsNestedItalicBoldAndFontColorWithCleanClosingRanges() {
        val text=cue(MimeTypes.APPLICATION_SUBRIP,
            srt("""<font color="#ff6600"><i>lean <b>strong</b></i></font> plain"""),padded=true)
        assertEquals("lean strong plain",text.toString())
        assertEquals(Typeface.ITALIC,flags(text,"lean"))
        assertEquals(Typeface.BOLD_ITALIC,flags(text,"strong"))
        assertEquals(0,flags(text,"plain"))
        val orange=Color.rgb(255,102,0)
        assertTrue(orange in colors(text,"lean"))
        assertTrue(orange in colors(text,"strong"))
        assertFalse(orange in colors(text,"plain"))
    }

    @Test fun webVttKeepsNativeClassColorAndNestedTags() {
        val text=cue(MimeTypes.TEXT_VTT,vtt("<c.lime><i>lean <b>strong</b></i></c> plain"),
            startUs=1_100_000L,lengthUs=2_150_000L)
        assertEquals("lean strong plain",text.toString())
        assertEquals(Typeface.ITALIC,flags(text,"lean"))
        assertEquals(Typeface.BOLD_ITALIC,flags(text,"strong"))
        assertEquals(0,flags(text,"plain"))
        assertTrue(Color.GREEN in colors(text,"strong"))
        assertFalse(Color.GREEN in colors(text,"plain"))
    }

    @Test fun commonEscapedSrtColorAndItalicsDoNotRenderAngleTagsAsText() {
        val text=cue(MimeTypes.APPLICATION_SUBRIP,
            srt("&lt;font color=&quot;#ff0000&quot;&gt;&lt;i&gt;red&lt;/i&gt;&lt;/font&gt; plain"))
        assertEquals("red plain",text.toString())
        assertEquals(Typeface.ITALIC,flags(text,"red"))
        assertTrue(Color.RED in colors(text,"red"))
        assertEquals(0,flags(text,"plain"))
        assertFalse(Color.RED in colors(text,"plain"))
    }

    @Test fun escapedVttStylesCanCoexistWithNativeVttCssAndPosition() {
        val input="""
            WEBVTT

            STYLE
            ::cue(.original) { color: #0088ff; }

            00:00:01.100 --> 00:00:03.250 line:20% position:45% align:start
            <c.original>native</c> &lt;span style=&quot;color: #ff0000&quot;&gt;&lt;i&gt;styled&lt;/i&gt;&lt;/span&gt;&lt;br&gt;last
        """.trimIndent()+"\n\n"
        val event=parse(MimeTypes.TEXT_VTT,input).single()
        assertEquals(1_100_000L,event.startTimeUs)
        assertEquals(2_150_000L,event.durationUs)
        val cue=event.cues.single()
        assertEquals(.20f,cue.line,.001f)
        assertEquals(.45f,cue.position,.001f)
        val text=requireNotNull(cue.text)
        assertEquals("native styled\nlast",text.toString())
        assertTrue(Color.rgb(0,136,255) in colors(text,"native"))
        assertTrue(Color.RED in colors(text,"styled"))
        assertEquals(Typeface.ITALIC,flags(text,"styled"))
        assertEquals(0,flags(text,"last"))
        assertFalse(Color.RED in colors(text,"last"))
    }

    @Test fun plainSubtitleMathAndOrdinaryUnicodeStayLiteralAcrossFormats() {
        val source="2 &lt; 3; 5 &gt; 4; A &amp; B; {x+y}; &lt;signal&gt; Ж"
        val expected="2 < 3; 5 > 4; A & B; {x+y}; <signal> Ж"
        val s=cue(MimeTypes.APPLICATION_SUBRIP,srt(source))
        val v=cue(MimeTypes.TEXT_VTT,vtt(source),startUs=1_100_000L,lengthUs=2_150_000L)
        for(text in listOf(s,v)){
            assertEquals(expected,text.toString())
            assertEquals(0,flags(text,"signal"))
            assertTrue(colors(text,"signal").isEmpty())
        }
    }

    @Test fun nativeAssStyleColorAndTypefaceStillReachSpans() {
        val text=cue(MimeTypes.TEXT_SSA,ass("Accent sample","Accent"))
        assertEquals("Accent sample",text.toString())
        assertEquals(Typeface.BOLD_ITALIC,flags(text,"Accent"))
        assertTrue(Color.BLUE in colors(text,"Accent"))
    }

    @Test fun assInlineTagsStyleRunsAndResetToTheOriginalStyle() {
        val text=cue(MimeTypes.TEXT_SSA,
            ass("""plain {\i1\c&H0000FF&}red {\b1}loud{\r} reset {\b1}heavy{\b0}\Nlast"""))
        assertEquals("plain red loud reset heavy\nlast",text.toString())
        assertEquals(Typeface.ITALIC,flags(text,"red"))
        assertEquals(Typeface.BOLD_ITALIC,flags(text,"loud"))
        assertEquals(0,flags(text,"reset"))
        assertEquals(Typeface.BOLD,flags(text,"heavy"))
        assertEquals(0,flags(text,"last"))
        assertTrue(Color.RED in colors(text,"red"))
        assertTrue(Color.RED in colors(text,"loud"))
        assertFalse(Color.RED in colors(text,"reset"))
        assertFalse(Color.RED in colors(text,"heavy"))
    }

    @Test fun matroskaAssUsesItsInitializedFormatRatherThanTreatingFieldsAsText() {
        val format="Format: Start, End, ReadOrder, Layer, Style, Name, MarginL, MarginR, MarginV, Effect, Text"
        val header=assHeader.substringBefore("[Events]")
        val data="""Dialogue: 0:00:01.00,0:00:03.00,7,0,Default,,0,0,0,,embedded {\c&H00FF00&\i1}green{\r} end"""
        val event=parse(MimeTypes.TEXT_SSA,data,initialization=listOf(format.encodeToByteArray(),header.encodeToByteArray())).single()
        assertEquals(1_000_000L,event.startTimeUs)
        assertEquals(2_000_000L,event.durationUs)
        val text=requireNotNull(event.cues.single().text)
        assertEquals("embedded green end",text.toString())
        assertTrue(Color.GREEN in colors(text,"green"))
        assertEquals(Typeface.ITALIC,flags(text,"green"))
        assertFalse(Color.GREEN in colors(text,"end"))
        assertEquals(0,flags(text,"end"))
    }

    @Test fun outputOptionsDoNotBringBackEarlierCuesDuringSeek() {
        val data=srt("<i>before</i>")+"2\n00:00:05,000 --> 00:00:06,000\n<b>after</b>\n\n"
        val event=parse(MimeTypes.APPLICATION_SUBRIP,data,OutputOptions.onlyCuesAfter(4_000_000L)).single()
        assertEquals(5_000_000L,event.startTimeUs)
        assertEquals(1_000_000L,event.durationUs)
        val text=requireNotNull(event.cues.single().text)
        assertEquals("after",text.toString())
        assertEquals(Typeface.BOLD,flags(text,"after"))
    }
}
